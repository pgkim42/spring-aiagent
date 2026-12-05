# 07. 세션 기반 대화형 어시스턴트

## 무엇을 배웠나

- **`SessionFeature`가 세션 ID별로 주 대화를 Session API에 보관한다.** 저장소는 `JdbcSessionRepository`이고 이벤트를 덧붙이기만 하는(append-only) 로그다. 컨텍스트가 길어지면 압축한다: `TurnCountTrigger(20)`으로 20턴이 넘으면 `WindowCompactionStrategy`가 최근 10턴만 창으로 남긴다. 밀려난 이벤트는 로그에 남아 있어 recall로 다시 찾을 수 있다.
- **세션 ID는 서버가 만든다(`assistant:<username>`).** 클라이언트가 세션 ID를 보내게 하면 남의 대화를 읽고 쓸 수 있다. Spring AI도 사용자끼리 대화가 합쳐지지 않도록 일부러 기본 세션을 두지 않았다. 인증된 사용자 이름에서 파생한 ID만 쓴다.
- **`SessionFeature`는 최상위 에이전트에만 붙인다.** 하위(서브) 에이전트에 붙이면 안 된다. 청구 에이전트와 어시스턴트 에이전트는 별개의 최상위 에이전트이고, 세션 기능은 어시스턴트 쪽에만 있다.
- **Flyway가 스키마의 유일한 소유자다.** `spring-ai-session-jdbc` jar의 `schema-postgresql.sql`을 `V5__ai_session.sql`로 복사하고, 스타터의 자체 초기화는 `spring.ai.session.repository.jdbc.initialize-schema: never`로 껐다. 스키마 주인이 둘이면 버전 추적이 깨진다.
- **도구 안에서 신원은 `CALLER`에서 꺼내고, 소유권 검사도 도구 안에서 한다.** 모델이 넘기는 인자(`claimId`)는 신뢰하지 않는다. 남의 신청과 없는 신청에는 똑같은 "찾을 수 없음" 메시지를 돌려 존재 여부가 새지 않게 한다.
- **취소는 원자적 `UPDATE … WHERE status='PENDING_APPROVAL'` + 체크포인트 삭제다.** 갱신된 행이 1일 때만 체크포인트를 지운다. 그래서 뒤늦게 온 승인 요청은 409를 받는다.
- **모델이 시작하는 파괴적 동작은 위험하다.** 대화 중 모호한 한마디가 취소로 이어질 수 있다. 소유권과 상태 검사는 막지만 "정말 취소할지"는 막지 못한다. 사람 확인 단계가 필요하다.
- **같은 세션에 동시 요청이 오면 `SessionFeature`가 실행 종료 시점에 `IllegalStateException`을 낸다.** 이를 409 `/problems/session-busy`로 바꿔 응답한다. 대안은 세션별로 요청을 직렬화(큐나 락)하는 것인데, 가상 스레드를 오래 붙잡고 분산 환경에서는 락을 공유해야 한다는 비용이 있다. 여기서는 빨리 실패시키는 쪽을 골랐다.
- **PII는 세션에 쓰기 전에 마스킹한다.** 메시지를 에이전트에 넘기기 전에 `PiiMasker.mask`를 거치므로 `AI_SESSION_EVENT`에 카드번호 원문이 남지 않는다. 모델 호출 직전의 `PiiMaskingInterceptor`는 두 번째 방어선이다.

## 코드 위치

- `src/main/java/dev/pgkim/expense/assistant/*` — `AssistantAgentConfig`(`assistantAgent` 빈), 도구(`listMyClaims`, `getMyClaim`, `cancelMyPendingClaim`), 컨트롤러·서비스
- `src/main/resources/db/migration/V5__ai_session.sql` — `AI_SESSION`, `AI_SESSION_INDEX`, `AI_SESSION_EVENT`
- `src/main/resources/prompts/assistant-system.st` — 시스템 프롬프트
- `src/test/java/dev/pgkim/expense/assistant/AssistantSessionTest.java` — 대화 연속성, 사용자 간 분리, 영속성, PII
- `src/test/java/dev/pgkim/expense/assistant/AssistantToolsAuthorizationTest.java` — 도구 권한, 취소 후 승인 409

## 실무 함정

- 세션 ID를 요청 본문이나 헤더로 받으면 사용자 간 대화가 섞이거나 탈취된다. 서버가 만든다.
- 도구가 "해당 신청은 다른 사람 것입니다"라고 답하면 신청 ID의 존재가 새어 나간다. 없음과 권한 없음을 같은 문구로 돌려준다.
- 체크포인트를 지우지 않고 상태만 바꾸면 승인 쪽이 오래된 실행을 재개할 수 있다. 취소는 상태 전이와 체크포인트 삭제를 한 흐름으로 묶고, 전이 조건은 `WHERE status='PENDING_APPROVAL'`로 건다.
- 상태 확인 후 갱신(check-then-act)으로 쓰면 취소와 승인이 동시에 올 때 둘 다 성공할 수 있다. 조건부 `UPDATE`의 갱신 행 수로 판단한다.
- 세션은 테스트 사이에도 DB에 남는다. 테스트는 고유한 문구를 쓰거나 `contains`로만 단언한다.
- 마스킹은 정규식이라 완전하지 않다. 세션 로그는 append-only라서 한 번 들어간 원문은 지우기 어렵다.

## 직접 해볼 과제

1. Spring AI 2.1 `@Tool(requiresConfirmation = true)`로 취소 전에 사람 확인 받기. 확인 없이는 `cancelMyPendingClaim`이 실행되지 않는 것을 테스트로 보이기.
2. 같은 세션의 동시 요청을 409 대신 세션별로 직렬화하도록 바꾸고, 두 방식의 응답 지연과 실패 모드를 비교해 보기.
3. `TurnCountTrigger`를 3으로 낮추고 대화를 이어 가며, 압축 뒤에 모델 프롬프트에 어떤 메시지가 남는지 `ScriptedChatModel.getPrompts()`로 확인하기.

## 확인 방법

```
./gradlew test --tests '*AssistantSessionTest' --tests '*AssistantToolsAuthorizationTest'
```

앱을 띄운 뒤 직접 대화해 본다.

```
curl -u alice:pass -H 'content-type: application/json' \
  -d '{"message":"내 대기 중인 신청 보여줘"}' \
  localhost:8080/api/assistant/messages

curl -u bob:pass -H 'content-type: application/json' \
  -d '{"message":"방금 내가 뭐라고 물었지?"}' \
  localhost:8080/api/assistant/messages
```

bob의 답에 alice의 질문이 나타나지 않아야 한다. DB에서는 `select session_id, message_content from ai_session_event where session_id = 'assistant:alice'`로 저장된 대화를 보고, 카드번호가 `****`로 가려졌는지 확인한다.
