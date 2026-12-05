# 05. 멱등한 결제 부작용

## 무엇을 배웠나

- **체크포인트는 노드가 끝난 뒤에 저장된다.** `pay` 노드가 결제를 요청하고 반환하기 전후 어디에서든 프로세스가 죽으면, 그 노드의 체크포인트는 아직 없다. 같은 run id로 다시 실행하면 마지막 체크포인트(`evaluate`까지)에서 재개하고 `pay`를 처음부터 다시 실행한다. "부작용은 일어났는데 기록은 없는" 틈이 항상 존재하므로 노드는 최소 한 번(at-least-once) 실행된다고 가정해야 한다.
- **병렬 노드는 하나의 원자 단위다.** 병렬로 묶인 노드는 전체가 끝나야 체크포인트가 저장된다. 하나만 끝나고 죽어도 재개 시 묶음 전체가 다시 실행된다. 그 안의 부작용도 모두 멱등이어야 한다.
- **멱등성 키는 run id로 정했다.** `PaymentCommand.idempotencyKey`에 `ctx.getRunId().runId()`(= claim id)를 쓴다. 재시도·resume에서도 같은 값이고, claim마다 한 번의 실행이라 claim 사이에서는 겹치지 않는다. 호출 시각이나 랜덤 값을 키로 쓰면 재시도마다 키가 달라져 중복 결제가 된다.
- **멱등성은 DB 유니크 제약으로 강제한다.** `payment_request.idempotency_key`는 `unique`이고, `FakeErpClient`는 `INSERT … ON CONFLICT (idempotency_key) DO NOTHING RETURNING id`를 쓴다. 행이 반환되면 새 결제, 아니면 기존 행을 키로 조회해 `duplicate=true`로 돌려준다. "먼저 조회하고 없으면 삽입"은 두 요청이 동시에 조회를 통과하면 둘 다 삽입하므로 레이스다.
- **인터셉터 순서: 나중에 설치한 것이 바깥이다.** `create(store, innerInterceptors)`는 `innerInterceptors`를 `CheckpointFeature` 활성화 전에 설치한다. 그래서 테스트의 크래시 인터셉터는 체크포인트 인터셉터 안쪽에서 돈다. `pay`가 `proceed`로 결제를 끝낸 뒤 예외를 던지면 체크포인트 저장 전에 터지므로 "결제 직후, 체크포인트 직전" 크래시를 정확히 재현한다. 바깥에 설치하면 체크포인트가 이미 저장된 뒤라 이 틈을 재현하지 못한다.
- **외부 시스템이 멱등성 키를 지원하지 않는다면** 우리 쪽에서 outbox(결제 요청을 먼저 같은 트랜잭션으로 기록하고 별도 워커가 전송·상태 추적)를 두어야 한다. 이 프로젝트는 구현하지 않았다.
- **5단계의 DECIDING 한계가 완화된다.** 승인 resume 도중 프로세스가 죽어 claim이 DECIDING에 남아도, 체크포인트가 남아 있고 결제가 멱등이므로 resume을 다시 시도해도 이중 결제가 나지 않는다. 복구 경로 자체는 여전히 없지만 재시도가 안전하다는 전제는 이제 성립한다.

## 코드 위치

- `src/main/java/dev/pgkim/expense/payment/*` — `PaymentCommand`, `PaymentReceipt`, `FakeErpClient`
- `src/main/java/dev/pgkim/expense/agent/ClaimAgentFactory.java` — `pay` 노드와 `create(store, innerInterceptors)`
- `src/main/resources/db/migration/V3__payment_request.sql` — `payment_request` 테이블과 유니크 제약
- `src/test/java/dev/pgkim/expense/payment/PaymentIdempotencyTest.java` — 크래시 주입, 이중 승인, 자동 승인 결제

## 실무 함정

- 키를 매 시도마다 새로 만들면(UUID, 시각) 멱등성이 사라진다. 키는 "논리적 작업 하나"에 고정되어야 한다.
- check-then-insert는 단일 스레드 테스트에서는 통과하지만 동시 요청에서 깨진다. 제약과 `ON CONFLICT`로 DB가 판정하게 한다.
- 키가 같은데 금액이 다른 요청이 오면 기존 결과를 그대로 돌려줄지 오류로 볼지 정해야 한다. 여기서는 기존 행을 돌려준다.
- 크래시 인터셉터를 체크포인트 바깥에 설치하면 테스트가 틈을 놓친다. 순서를 확인하지 않은 크래시 테스트는 아무것도 증명하지 못한다.
- 결제 성공 후 `claim` 상태 저장(`ClaimService`)이 실패하는 경우는 에이전트 바깥의 틈이다. 이 단계에서는 다루지 않는다.

## 직접 해볼 과제

1. 결제 요청과 `claim` 상태 변경을 한 트랜잭션으로 묶고, 외부 호출은 outbox 테이블에 적재한 뒤 별도 워커가 전송하도록 바꿔 보기.
2. 같은 키에 다른 금액이 들어오면 `duplicate`가 아니라 충돌 오류로 처리하도록 `FakeErpClient`를 바꾸고 테스트 추가.
3. DECIDING에 남은 claim을 같은 팀장이 재시도해 resume하는 경로를 추가하고, 이번에는 결제 후 크래시를 주입해 검증하기.

## 확인 방법

```
./gradlew test --tests '*PaymentIdempotencyTest' --tests '*FakeErpClientTest'
```

첫 실행이 `RunException`으로 실패한 뒤 `payment_request`가 1행이고 `agent_checkpoint`가 남아 있는지, 두 번째 실행이 PAID를 돌려주고 모델 프롬프트 수가 늘지 않으며 `payment_request`가 여전히 1행인지 확인한다.
