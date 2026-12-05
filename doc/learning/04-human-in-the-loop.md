# 04. 사람 승인(Human-in-the-loop)

## 무엇을 배웠나

- **interrupt 노드는 실행을 멈추고 payload를 밖으로 던진다.** `AgentNodes.interrupt("managerApproval", …)`는 첫 실행에서 `InteractionRequiredException`을 던진다. 예외의 `getPayload()`가 `ApprovalRequest(question, assessment)`이고, `ClaimService.submit`이 이를 잡아 `PENDING_APPROVAL`로 저장한 뒤 201로 응답한다. 예외는 실패가 아니라 "사람 차례"라는 신호다.
- **resume은 마지막 체크포인트에서 다시 시작하고, 멈췄던 노드를 다시 실행한다.** `resumeResult(runId, ManagerDecision)`을 부르면 interrupt 노드가 다시 실행되어 이번에는 resume 값을 반환한다. 그래서 interrupt 앞의 노드는 체크포인트 전에 끝나 있어야 하고(추출·평가는 재실행되지 않는다), interrupt 노드 자체에는 부작용을 두면 안 된다. 테스트에서 재시작 뒤 resume해도 모델 프롬프트 수가 늘지 않는 것으로 확인한다.
- **run storage와 attributes는 다르다.** run storage(`claimRequest`, `assessment`)는 체크포인트에 저장되어 resume 때 복원된다. attributes(`CALLER`, `MAX_ITERATIONS`)는 resume 때 다시 계산된다. `CALLER`는 저장된 claim 행의 신청자에서 구하므로, HTTP 호출자가 bob이어도 resume된 실행의 CALLER는 여전히 신청자(alice)다. 승인자가 도구 권한을 가로채지 못한다.
- **체크포인트 저장소를 PostgreSQL에 둔 이유.** 파일/메모리 저장소는 재시작이나 다중 인스턴스에서 resume이 깨진다. `JdbcCheckpointStore`는 `save`/`getLatestSnapshot`/`delete` 세 메서드짜리 SPI 구현이고, `(session_id, run_id)` 기준 upsert로 최신 스냅샷만 보관한다. 실행이 끝나면 체크포인트는 삭제된다.
- **승인 상태는 `expense_claim`에도 있다.** 체크포인트는 run 단위 키로만 찾을 수 있어 "내 팀원의 승인 대기 목록"을 질의할 수 없다. 목록과 권한 판단은 `expense_claim`(status, 신청자의 manager_id)으로 하고, 체크포인트는 실행 복구 전용이다.
- **DECIDING 가드가 이중 승인을 막는다.** `UPDATE expense_claim SET status='DECIDING' … WHERE id=? AND status='PENDING_APPROVAL'`가 0행이면 409다. 동시에 두 요청이 와도 DB가 한쪽만 통과시킨다(`ApprovalConcurrencyTest`는 {200, 409}를 검증).
- **검사 순서.** 없는 claim → 404, 본인 claim → 403, 신청자의 팀장이 아님 → 404(존재 노출 방지), 그다음 DECIDING 전이 → 409. 본인 승인(403)을 404보다 먼저 보되 claim 존재 확인 뒤에 둔다.
- **알려진 한계.** resume 도중 프로세스가 죽으면 claim이 DECIDING에 남는다. 체크포인트는 남아 있고 6단계 결제는 멱등으로 만들 예정이라 재시도해도 안전하지만, 복구 경로는 아직 없다. FAILED 건을 다시 돌리는 재시도 API도 없다.

## 코드 위치

- `src/main/java/dev/pgkim/expense/agent/ClaimAgentFactory.java` — 그래프 구성(evaluate → managerApproval → applyDecision)과 `CheckpointFeature` 활성화
- `src/main/java/dev/pgkim/expense/agent/JdbcCheckpointStore.java` — PostgreSQL `CheckpointStore`
- `src/main/resources/db/migration/V2__agent_checkpoint.sql` — `agent_checkpoint` 테이블
- `src/main/java/dev/pgkim/expense/approval/*` — 승인 목록/결정 API
- `src/main/java/dev/pgkim/expense/claim/ClaimService.java` — `InteractionRequiredException` 처리와 `PENDING_APPROVAL` 저장

## 실무 함정

- interrupt 노드에 부작용(메일 발송, 결제)을 넣으면 resume 때 다시 실행된다. 부작용은 interrupt 뒤 노드로 보내거나 멱등으로 만든다.
- 엣지 조건 predicate는 순수해야 한다. 재실행·복원 때 같은 결과가 나와야 한다. 조건 엣지를 무조건 엣지보다 먼저 추가해야 한다.
- 체크포인트에 들어가는 값은 JSON 직렬화 가능해야 한다. 스키마(레코드)를 바꾸면 이미 저장된 대기 건이 역직렬화되지 않을 수 있다.
- 승인 API는 호출자의 권한(role)과 소유 관계(팀장)를 둘 다 확인해야 한다. role만 보면 다른 팀 팀장이 승인할 수 있다.
- resume이 실패했을 때 `DECIDING`을 `PENDING_APPROVAL`로 되돌리면 안 된다. 체크포인트는 노드마다 저장되므로 실패 시점의 체크포인트가 이미 `managerApproval`을 지났을 수 있다. 그 상태에서 다음 resume은 새 결정을 읽지 않고 이어서 실행한다. 그래서 반려가 무시되고 지급될 수 있다. 이 프로젝트는 최종 리뷰(F2)에서 이 문제를 찾았고, 지금은 `FAILED`로 종결한다. 프로세스가 죽으면 이 처리조차 실행되지 않아 건이 `DECIDING`에 남는다. 과제 1과 2가 이 경우를 다룬다.

## 직접 해볼 과제

1. DECIDING 건을 같은 팀장이 재시도하는 경로 추가 (체크포인트가 남아 있는지 확인한 뒤 resume을 다시 시도).
2. FAILED 건을 다시 실행하는 재시도 API 추가.
3. 승인 대기 시간이 길어진 건을 자동으로 상위 팀장에게 에스컬레이션하는 스케줄러 추가.

## 확인 방법

```
./gradlew test --tests '*JdbcCheckpointStoreTest' --tests '*ApprovalFlowTest' --tests '*ApprovalAuthorizationTest' --tests '*ApprovalConcurrencyTest'
```

재시작 시나리오는 `bootRun`으로 직접 확인한다: alice로 승인 대상 경비를 제출(PENDING_APPROVAL) → 앱 종료 → 앱 재시작 → bob으로 `POST /api/approvals/{id}` → APPROVED가 되고 `agent_checkpoint` 행이 사라지는지 확인.
