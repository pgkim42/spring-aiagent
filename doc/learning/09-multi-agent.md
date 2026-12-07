# 09. 멀티 에이전트: GraphAgent로 서브에이전트 조율하기

## 무엇을 배웠나

- **GraphAgent vs ModelGraphAgent**: `ModelGraphAgent`는 그래프 전체가 하나의 모델 컨텍스트를 공유하고 모델 노드를 가질 수 있다. `GraphAgent`는 모델이 없는 순수 오케스트레이터라서 일반 노드·`subAgent`·interrupt·`parallel` 노드만 쓴다. 모델이 필요한 일은 서브에이전트(`ModelGraphAgent`)에 맡긴다.
- **서브에이전트 vs 서브그래프**: 서브그래프는 같은 에이전트의 한 부분이라 도구·지시문·반복 예산을 부모와 나눈다. 서브에이전트는 자기만의 모델 설정, 도구, 지시문, 입출력 타입을 갖는 독립 에이전트다. 그래서 에이전트마다 도구를 다르게 줄 수 있다.
- **컨텍스트 전파**: `DELEGATED`(subAgent 기본값, 부모 컨텍스트를 이어 쓴다), `FORKED`(복제해서 따로 쓴다. parallel 가지의 기본값이고 `DELEGATED`는 거부된다), `ISOLATED`(부모 값을 물려받지 않는다). 정책 검토 가지는 `FORKED`에 `MAX_ITERATIONS=10`을 따로 줘서 반복 예산을 작게 묶었다.
- **parallel + 사용자 정의 `SelectionPolicy`**: 판정이 승인 필요(`NEEDS_APPROVAL`)일 때만 `review` 병렬 노드를 지난다. 정책 검토(선택 가지)와 승인 질문 작성(필수 가지)을 동시에 돌린다. `RequiredBranchesPolicy`는 필수 가지가 실패하면 전체를 실패시키고, 선택 가지가 실패하거나 시간 안에 못 끝나도 필수 가지 결과만으로 진행한다. 타임아웃 30초는 `withTimeout`으로 건다.
- **combiner의 null**: 선택되지 않은 가지의 출력은 `null`로 들어온다. 그래서 `ReviewBundle.notes`가 null이면 "검토 의견 없음"이다.
- **parallel 노드는 체크포인트에서 원자적**: 가지 안에서는 체크포인트가 남지 않는다. 승인 대기 뒤 재개하면 parallel 노드는 이미 끝난 것으로 복원되고 다시 돌지 않는다(`ApprovalFlowTest`에서 reviewer 프롬프트 수가 그대로인지 본다).
- **에이전트별 최소 권한**: 추출 에이전트는 `lookupMerchant`, `findMyRecentClaims`만, 정책 검토 에이전트는 `lookupPolicy`만 본다. 서로의 도구가 모델에 노출되지 않는다.
- **설명은 실패해도 되지만 결정은 실패하면 안 된다**: 정책 검토는 매니저를 돕는 설명일 뿐이고 `PolicyNotes`는 판정에 영향을 주지 않는다. 검토 모델이 죽어도 결정은 나가야 하므로 선택 가지로 두었다. 반대로 매니저가 읽을 승인 질문은 결정적 코드가 만드는 필수 가지다. 중복 검사는 판정의 입력이라 병렬 검토에 넣지 않고 판정 전에 순서대로 돈다.
- **ThreadLocal 한계**: 병렬 가지는 별도 (가상) 스레드에서 돈다. 요청 스레드의 `ThreadLocal`(예: 보안 컨텍스트)은 넘어오지 않으므로 호출자 신원은 `CALLER` attribute로 상속시킨다. 컨텍스트마다 저장소가 따로라서 실행 전체에서 공유할 값은 루트 저장소(`ctx.getRoot().getStorage()`)에 둔다.
- **테스트에서 모델 둘을 표식으로 라우팅**: 시스템 프롬프트 첫 줄 `[정책 검토 에이전트]`를 보고 `TestModelConfiguration`이 검토 호출을 `ReviewerModel`로 보낸다. 한 스크립트 큐를 같이 쓰면 병렬로 도는 두 에이전트의 응답 순서가 스레드 스케줄링에 따라 달라져 테스트가 비결정적이 되기 때문이다.

## 코드 위치

- `src/main/java/dev/pgkim/expense/agent/ClaimAgentFactory.java`: 최상위 `GraphAgent`, extract/policy 서브에이전트, parallel `review` 노드 조립
- `src/main/java/dev/pgkim/expense/agent/review/*`: `PolicyNotes`, `ReviewBundle`, `RequiredBranchesPolicy`
- `src/main/java/dev/pgkim/expense/agent/tools/PolicyTools.java`: 정책 검토 에이전트 전용 도구
- `src/main/resources/prompts/policy-review-system.st`: 정책 검토 시스템 프롬프트(첫 줄 `[정책 검토 에이전트]`)
- 테스트: `agent/review/RequiredBranchesPolicyTest`, `agent/ParallelReviewTest`, `agent/LeastPrivilegeTest`, `approval/ApprovalFlowTest`, `TestModelConfiguration`

## 실무 함정

- 선택 가지 실패를 삼키면 원인이 사라진다. 노트가 null이어도 감사 기록(`agent_audit_event`의 `review[policy]/...` 경로)에서 실패를 확인할 수 있어야 한다.
- `SelectionPolicy`의 타임아웃은 라이브러리가 벽시계로 발동한다. 단위 테스트는 `timedOut` 플래그를 직접 넘겨 정책 판단만 확인할 뿐, 실제 30초 경과 동작은 검증하지 않는다.
- parallel 노드가 원자적이라 가지 하나가 느리면 노드 전체가 기다린다. 필수/선택 구분과 타임아웃이 없으면 LLM 지연이 그대로 요청 지연이 된다.
- 서브에이전트에도 상위 인터셉터·기능(PII 마스킹, 감사)이 적용되지만 `CheckpointFeature`/`SessionFeature`는 서브에이전트에 켜면 예외가 난다.
- LLM 설명을 판정에 섞으면 비결정성이 결정으로 새어든다. `PolicyNotes`는 표시·저장에만 쓴다.

## 직접 해볼 과제

1. `RequiredBranchesPolicy`의 선택 가지를 하나 더(예: 가맹점 평판 검토) 추가하고 combiner가 null을 어떻게 받는지 확인해 보자.
2. 정책 검토 가지의 `ExecutionContextPropagation`을 `ISOLATED`로 바꿨을 때 `CALLER`·`MAX_ITERATIONS` 상속이 어떻게 달라지는지 `javap`와 테스트로 확인해 보자.
3. `ReviewerModel`에 지연을 넣어 30초 타임아웃 경로(선택 가지 탈락, 필수 가지만 선택)를 실제로 발동시키는 별도 테스트를 만들어 보자.

## 확인 방법

- `./gradlew test --tests '*RequiredBranchesPolicyTest' --tests '*ParallelReviewTest' --tests '*LeastPrivilegeTest' --tests '*ApprovalFlowTest'`
- 감사 기록: `select path from agent_audit_event where run_id = '<claim id>'`에서 `duplicate` 경로를 보고, 승인이 필요한 건이면 `review[policy]`, `review[question]` 경로도 확인한다.
- 응답 JSON의 `reviewNotes`(승인 필요 건에서 검토 모델 정상 시 요약, 검토 실패나 자동 처리 건은 null)와 `approvalQuestion`에 요약이 붙는지 본다.

## 내부 구조에 묶인 테스트 단언 변경

없음

## 평가 비교

같은 30건 데이터셋을 `gpt-6-luna`로 1회씩 실행한 결과예요. 재구성 전 값은 stage 9 기준선 1회차와 게이트 실패 확인용 2회차를 함께 적었어요.

| 지표 | 재구성 전(1회차 / 2회차) | 재구성 후 |
| --- | --- | --- |
| 금액 정확도 | 0.967 / 1.000 | 1.000 |
| 판정 정확도 | 0.967 / 1.000 | 1.000 |
| FAILED 비율 | 0.033 / 0.000 | 0.000 |
| 케이스당 지연 | 9.3초 / 8.0초 | 17.3초 |
| 케이스당 토큰(prompt / completion) | 1,520 / 99 · 1,596 / 104 | 2,877 / 214 |

- 추출 품질은 그대로예요. 추출 에이전트와 프롬프트를 바꾸지 않았으니 당연한 결과예요.
- 지연과 토큰은 거의 두 배가 됐어요. 정책 검토 에이전트가 모델을 한 번 더 부르기 때문이에요(도구 호출 루프 포함). 중복 검사와는 병렬로 돌지만 추출이 끝난 뒤에 시작하므로, 추출 시간에 검토 시간이 더해져요.
- 실무 판단: 설명용 에이전트는 비용이 공짜가 아니에요. 그래서 이후에 승인이 필요한 건에만 검토를 돌리도록 바꿨어요(아래 "이후 변경").
- 실제 표면에서 자동 승인 건 하나가 `reviewNotes: null`로 끝난 적이 있었어요. 선택 갈래가 실패했는데 기록이 없어서 원인을 알 수 없었어요. 그래서 `RequiredBranchesPolicy`가 선택 갈래를 빼고 진행할 때 실패 원인이나 시간 초과를 WARN 로그로 남기도록 고쳤어요. 같은 유형의 영수증을 다시 두 번 신청했을 때는 둘 다 검토 의견이 붙었어요.

## 이후 변경: 정책 검토를 승인 경로로 옮김

처음 구조는 모든 신청에서 정책 검토와 중복 검사를 병렬로 돌렸어요. 그런데 검토 의견은 매니저가 승인할 때만 읽어요. 자동 지급, 반려, 정보 요청 건에서는 아무도 읽지 않는 의견에 모델 비용과 시간을 쓰고 있었어요.

- 지금 순서: `keep` → `duplicate`(결정적) → `evaluate` → 승인 필요일 때만 `review`(정책 검토 ‖ 승인 질문) → `prepareApproval` → `managerApproval`
- 검토 에이전트는 이제 추출 결과와 함께 "승인이 필요한 이유"(판정 사유)를 입력으로 받아요. 매니저가 확인할 점에 맞춘 의견을 쓰게 하려는 거예요.
- `prepareApproval` 노드 이름은 그대로 두었어요. 승인 대기 체크포인트는 "마지막으로 끝난 노드"를 이름으로 기억하고 재개는 그다음 노드부터 시작해요. 이름을 바꾸면 이미 대기 중인 건을 재개할 수 없어요.
- 바뀐 테스트: `ParallelReviewTest`는 자동 승인 건에서 검토 모델이 불리지 않는 것을 확인해요. `LeastPrivilegeTest`는 검토 에이전트의 도구를 보려고 한도를 넘는 택시 건을 써요.

같은 30건 데이터셋을 `gpt-6-luna`로 1회 돌린 결과예요. 한 번씩만 돌린 값이라 흔들림이 있을 수 있어요.

| 지표 | 모든 건 검토(재구성 후) | 승인 필요 건만 검토 |
| --- | --- | --- |
| 금액 정확도 | 1.000 | 1.000 |
| 판정 정확도 | 1.000 | 1.000 |
| FAILED 비율 | 0.000 | 0.000 |
| 케이스당 지연 | 17.3초 | 6.6초 |
| 케이스당 토큰(prompt / completion) | 2,877 / 214 | 2,103 / 168 |

- 토큰이 재구성 전(1,520 / 99)까지 내려가지 않은 건 평가셋 30건에 승인이 필요한 건(한도 초과, 외화, 주말, 심야)이 많아서 그 건들은 여전히 검토를 돌기 때문이에요.
