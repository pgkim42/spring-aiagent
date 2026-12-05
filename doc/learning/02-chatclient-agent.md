# 02. ChatClientAgent로 영수증 추출하기

## 무엇을 배웠나

- **`ChatClientAgent`는 기존 `ChatClient`를 감싸요.** `ChatClientAgent.of(chatClient, ExtractedExpense.class)`는 `Agent<String, ExtractedExpense>`를 돌려줘요. 입력은 문자열 하나, 출력은 구조화된 객체예요. `agent.result(input, new RunIdentification(sessionId, runId)).output()`으로 실행해요.
- **구조화 출력은 포맷 지시문으로 해요.** 출력 타입에 맞는 JSON 포맷 지시문이 모델 호출에 같이 나가요. 이 지시문은 요청에만 붙고 대화 기록에는 저장되지 않아요. 기록에는 사용자 입력과 모델 답변만 남아요.
- **에이전트의 instructions는 클라이언트의 `defaultSystem`이에요.** 시스템 프롬프트는 `ChatClient`를 만들 때 한 번 정해요. 에이전트 쪽에서 따로 지시문을 또 넣지 않아요.
- **메모리 advisor를 붙이지 않아요.** 실행(run)의 conversation이 이미 이력을 들고 있어서, `MessageChatMemoryAdvisor` 같은 걸 얹으면 이력이 두 번 들어가요.
- **프롬프트는 버전 관리되는 리소스 파일이에요.** `prompts/extract-system.st`로 분리해서 코드 수정 없이 diff로 변경 이력을 봐요.
- **입력에 기준일을 넣어요.** `기준일: 2026-12-05` 같은 줄을 사용자 메시지에 포함해요. 그러면 "어제", "지난 금요일" 같은 상대 날짜가 같은 값으로 풀려요. 이 기준일은 제출 시점에 한 번 정해서 DB에 저장해요. 나중에 재시도하거나 이어서 실행해도 `now()`가 바뀌지 않아서 결과가 같아요(resume-safe).
- **LLM은 추출만, 판단은 `PolicyEvaluator`가 해요.** 모델이 준 값에 정책을 적용해서 `Verdict`를 정하는 건 순수 함수예요. 상태 매핑은 AUTO_APPROVE→APPROVED, NEEDS_APPROVAL→PENDING_APPROVAL, REJECT→REJECTED, NEEDS_INFO→NEEDS_INFO예요.
- **403이 아니라 404를 줘요.** 본인도 매니저도 아닌 사용자가 남의 청구를 조회하면 404예요. 403을 주면 "그 ID의 청구가 존재한다"는 사실이 새요.
- **모델 실패는 FAILED로 남기고 502로 알려요.** `RunException`이 나면 청구를 `FAILED`로 저장하고 `application/problem+json`(`type` = `/problems/model-failure`)을 돌려줘요. 접수된 청구가 사라지지 않아서 나중에 추적할 수 있어요.
- **테스트는 `ScriptedChatModel`을 써요.** 실제 LLM은 느리고 비결정적이고 비용이 들어요. 스크립트된 모델은 정해진 JSON을 돌려주고 받은 프롬프트도 기록해서, 에이전트 배선과 프롬프트 내용을 결정적으로 검증할 수 있어요. 테스트마다 `reset()`해야 앞 테스트의 응답 큐나 프롬프트 기록이 새지 않아요.

## 코드 위치

- `src/main/java/dev/pgkim/expense/claim/`: `ClaimInput`, `ClaimView`, 컨트롤러, 서비스(에이전트 호출과 상태 저장).
- `src/main/resources/prompts/extract-system.st`: 추출용 시스템 프롬프트.
- `src/test/java/dev/pgkim/expense/claim/ClaimApiTest.java`: MockMvc 통합 테스트.
- `http/claims.http`: IntelliJ HTTP Client 요청 모음.

## 실무 함정

- **모델 출력은 믿으면 안 돼요.** 금액이 문자열로 오거나 필드가 빠질 수 있어요. 필드가 모두 nullable이고 누락은 `NEEDS_INFO`로 흘러가게 해야 해요.
- **영수증 원문을 로그에 남기지 마세요.** 개인정보와 카드 정보가 들어 있을 수 있어요.
- **상대 날짜를 모델이 `now()`로 해석하게 두면** 같은 입력도 날마다 결과가 달라져요. 기준일을 입력으로 주세요.
- **`RunException`을 잡아 FAILED로 저장하는 걸 빼먹으면** 500이 나고 청구 행도 남지 않아요.
- **스크립트 모델을 reset하지 않으면** 테스트 순서에 따라 결과가 달라져요.
- **404와 403을 섞지 마세요.** 인증 실패는 401, 존재 은닉이 필요한 소유권 검사는 404예요.

## 직접 해볼 과제

1. `prompts/extract-system.st`의 규칙 문구를 바꿔 보고, 어떤 영수증 입력에서 결과가 달라지는지 `ScriptedChatModel`이 아닌 실제 모델(`ModelConnectivityLlmTest` 방식)로 확인해 보세요.
2. 모델이 잘못된 JSON을 돌려주는 경우(`model.reply("not json")`)를 테스트로 추가하고, 지금 어떤 응답이 나가는지 확인한 뒤 의도한 동작으로 고쳐 보세요.
3. 기준일을 바꿔서(`TestClockConfiguration`) 같은 영수증이 다른 verdict를 받는 케이스(예: 제출 기한 초과)를 만들어 보세요.

## 확인 방법

```bash
./gradlew test --tests '*ClaimApiTest'
```

직접 실행해 보려면 앱을 띄우고 curl로 호출해요.

```bash
./gradlew bootRun
curl -u alice:pass -H 'content-type: application/json' -d '{"receiptText":"카카오T 택시 2026-12-04 08:10 12,000원"}' localhost:8080/api/claims
```
