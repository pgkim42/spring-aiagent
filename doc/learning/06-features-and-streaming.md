# 06. 운영 기능: PII 마스킹, 감사 추적, 메트릭, SSE 스트리밍

## 무엇을 배웠나

- **Hook · Interceptor · Listener는 역할이 다르다.**
  - Hook은 동기이며 실행(run) 경계에서 호출된다.
  - Interceptor는 동기이며 호출을 감싸서 입력을 바꾸고, 결과를 바꾸고, 재시도할 수 있다. 나중에 설치한 것이 바깥이다.
  - Listener는 비동기 관찰자다. 이벤트를 받기만 하고, `result()`가 반환되기 전에 처리가 끝난다.
- **감사 추적은 Interceptor로 만든다.** Listener가 받는 노드·도구·모델 이벤트에는 `path`만 있고 run id가 없다. run id가 필요한 감사 행(`agent_audit_event.run_id`)은 `ExecutionContext`를 받는 Interceptor에서만 만들 수 있다. 모델 호출은 메시지 개수와 토큰 수만 남기고 프롬프트 본문은 저장하지 않는다. 나머지 `detail`도 저장 전에 `PiiMasker.mask`를 거친다.
- **PII는 들어오는 곳과 모델을 부르는 곳, 두 군데에서 마스킹한다.** 입구(`ClaimService.prepare`)에서 영수증과 메모를 마스킹하면 DB의 `expense_claim`, 대화 이력, 체크포인트 스냅샷, 노드 이벤트, 세션에 원문이 남지 않는다. 입구를 우회하는 경로(승인 재개, 다른 입력 경로, 도구가 만든 텍스트)가 생겨도 모델 호출 직전의 `PiiMaskingInterceptor`가 모든 `UserMessage`를 다시 마스킹해 모델 제공자로 나가는 것을 막는다. 둘 중 하나만 있으면 다른 쪽 경로로 원문이 샌다.
- **ThreadLocal은 병렬 가지로 전파되지 않는다.** MDC나 트레이싱 컨텍스트를 ThreadLocal에 두면 병렬 노드가 도는 다른 스레드에서는 비어 있다. 그래서 감사 행에는 ThreadLocal 대신 `ctx.getRunId()`와 `ctx.getPath()`를 쓴다.
- **스트리밍은 가상 스레드 + 블로킹 루프다.** `spring.threads.virtual.enabled: true`로 요청 처리를 가상 스레드에서 돌리고, SSE 쪽은 `Thread.ofVirtual()`에서 `AgentRun.events()`를 `while (events.receiveNext())`로 읽는다. 블로킹이어도 가상 스레드라 비용이 작다. `Source`는 소비자가 느리면 생산자가 기다리는 역압(backpressure)을 가진다. 클라이언트가 끊기면 `emitter.onCompletion/onTimeout/onError`에서 `run.cancel()`을 호출하고, `AgentRun`은 `try-with-resources`로 `close()`한다.
- **SSE 이벤트 계약**

  | event | data |
  | --- | --- |
  | `node` | `{"phase":"started"\|"completed","path":…,"node":…}` |
  | `tool` | `{"name":…}` (인자는 보내지 않는다) |
  | `text` | `{"text":…}` (모델 텍스트 조각) |
  | `result` | `ClaimView` JSON |
  | `interrupted` | `ClaimView` JSON (승인 대기) |
  | `error` | `{"type":"/problems/model-failure"}` |

- **메트릭**: `expense.claims.decided`(태그 `outcome`)와 `expense.claims.agent.duration`은 `ClaimMetrics`가 기록한다. 동기·스트림 두 경로가 같은 종료 메서드(`complete`/`pending`/`failed`)를 거치므로 집계가 어긋나지 않는다. 토큰 사용량은 Spring AI가 `gen_ai.client.token.usage`로 이미 기록한다.
- **개발 DB를 초기화해야 한다.** 3~6단계에서 저장된 영수증은 마스킹되지 않았다. `docker compose down -v`로 볼륨을 지우고 다시 올린다.

## 코드 위치

- `src/main/java/dev/pgkim/expense/observability/*` — `PiiMasker`, `PiiMaskingInterceptor`, `AuditTrailFeature`, `ClaimMetrics`
- `src/main/java/dev/pgkim/expense/claim/ClaimService.java` — `prepare`, `submit`, `stream`, 종료 메서드, `cancelledByClient`
- `src/main/java/dev/pgkim/expense/claim/ClaimController.java` — `POST /api/claims/stream`
- `src/main/java/dev/pgkim/expense/agent/ClaimAgentFactory.java` — 마스킹 인터셉터와 감사 Feature 설치
- `src/main/resources/db/migration/V4__agent_audit_event.sql` — 감사 테이블
- `src/test/java/dev/pgkim/expense/claim/ClaimStreamApiTest.java` — SSE 시나리오

## 실무 함정

- 정규식 마스킹은 완전하지 않다. 카드번호, 주민번호, 휴대폰, 이메일 형식이 아닌 개인정보(이름, 주소)는 지나간다. 구분자도 하이픈, 공백, 점만 알아본다. 마스킹은 안전망이지 분류기가 아니다.
- 감사 행에 프롬프트나 원문을 넣으면 마스킹 실수가 그대로 영구 저장된다. 모델 호출은 개수와 토큰만 남긴다.
- SSE에서 도구 인자를 그대로 내보내면 클라이언트 화면과 프록시 로그로 PII가 샌다.
- 클라이언트가 끊겨도 실행을 취소하지 않으면 모델 호출과 결제 노드가 계속 돈다. 취소 시 접수 단계(`RECEIVED`) 청구만 `FAILED`로 바꾸고 이미 종료된 상태는 덮어쓰지 않는다.
- `emitter.complete()` 이후의 `send`는 예외가 난다. 전송 실패는 "클라이언트 이탈"로 취급해 한곳에서 처리한다.
- 인터셉터 순서를 헷갈리지 말 것. 마스킹 인터셉터는 체크포인트 뒤에 설치해 바깥에서 돈다.

## 직접 해볼 과제

1. `PiiMasker`에 여권번호나 계좌번호 형식을 추가하고, 마스킹 전후 값을 비교하는 단위 테스트를 만들어 보기.
2. `agent_audit_event`를 run id로 조회하는 `GET /api/claims/{id}/audit` 엔드포인트를 만들고 팀장도 볼 수 있게 권한 규칙 붙이기.
3. 스트림 도중 클라이언트를 끊는 통합 테스트를 만들어 `cancelledByClient`가 실제 연결 종료로 호출되는지 확인하기.
4. `Thread.ofVirtual()` 대신 `ExecutorService`를 주입받아 스트림 소비를 실행하도록 바꾸고, 동시 접속 수 제한을 추가해 보기.

## 확인 방법

```
./gradlew test --tests '*ClaimStreamApiTest' --tests '*ClaimApiTest'
```

앱을 띄운 뒤 스트림을 직접 본다.

```
curl -N -u alice:pass -H 'content-type: application/json' \
  -d '{"receiptText":"택시 영수증 12,000원 카드 1234-5678-9012-3456"}' \
  localhost:8080/api/claims/stream
```

`event:node`가 먼저 나오고 마지막에 `event:result`(또는 `interrupted`)가 오는지, DB의 `receipt_text`에 카드번호 앞자리가 `****`로 저장됐는지 확인한다. 토큰 메트릭은 다음으로 본다.

```
curl -u bob:pass localhost:8080/actuator/metrics/gen_ai.client.token.usage
```
