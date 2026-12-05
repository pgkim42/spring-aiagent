# 00. 개발 환경과 모델 연결

## 무엇을 배웠나

- **에이전트 = 모델 + 하네스.** 모델은 다음 글자를 예측할 뿐이에요. 도구 호출 루프, 메모리, 권한, 검사처럼 모델을 감싸서 일을 하게 만드는 부분이 하네스예요. Spring AI 2.1의 `ChatClient`가 기본 하네스이고, Spring AI Agent는 그 위에 타입 있는 `Agent<I, O>`, 그래프, 체크포인트를 더해요.
- **프록시 구조.** 앱은 `spring-ai-starter-model-openai`로 OpenAI API를 부른다고 생각하지만, 실제 요청은 로컬 CLIProxyAPI(`http://localhost:8317/v1`)로 가요. 프록시가 그 요청을 Codex(ChatGPT 계정) 쪽으로 보내 줘요. 앱 코드는 프록시가 있는지 모르고, `base-url`만 바꾸면 진짜 OpenAI로도 그대로 갈 수 있어요.
- **Responses API와 Chat Completions API.** Spring AI 2.1은 둘 다 지원하고 `spring.ai.openai.chat.api`로 고를 수 있어요. 블로그에 따르면 GPT-5.4 이후 모델은 reasoning을 켠 채 도구를 호출하는 기능을 Responses에서만 지원해요. 그래서 `responses`를 기본으로 정했어요.
  - 모델 ID 키는 모드마다 달라요. responses 모드는 `spring.ai.openai.responses.model`, chat-completions 모드는 `spring.ai.openai.chat.model`이에요. 이 프로젝트는 둘 다 `${EXPENSE_AGENT_MODEL}`로 채워서 모드를 바꿔도 설정이 맞게 해 두었어요.
- **실모델 테스트를 분리하는 이유.** `./gradlew test`는 `llm` 태그를 빼고 `ScriptedChatModel`로만 돌아요. 그래서 키와 네트워크가 없어도 항상 같은 결과가 나와요. 실제 모델 검증은 `./gradlew llmTest`로 따로 해요. CI에서 LLM을 부르면 느리고, 돈이 들고, 결과가 흔들려요.

## 코드 위치

- `build.gradle.kts`
  - `springAiAgentVersion` 변수로 Spring AI Agent 버전을 한 곳에서 관리해요.
  - `tasks.test`는 `llm` 태그를 제외하고, `llmTest`는 `llm` 태그만 실행해요. `llmTest`는 `.env`를 읽어요.
  - Colima 소켓을 감지하는 코드가 있어요.
- `src/main/resources/application.yml`: 프록시 주소, 키, 모델, API 모드를 설정해요.
- `src/test/resources/application-test.yml`: `spring.ai.model.chat=none`으로 실제 채팅 모델의 자동 구성을 꺼요.
- `src/test/java/dev/pgkim/expense/TestModelConfiguration.java`: `ScriptedChatModel` 빈을 등록해요.
- `src/test/java/dev/pgkim/expense/connectivity/ModelConnectivityLlmTest.java`: 연결 스파이크 5종이에요.
- `src/main/java/dev/pgkim/expense/config/TimeConfig.java`: Asia/Seoul `Clock` 빈이에요.

## 스파이크 결과 (2026-12-05)

| 확인 항목 | responses | chat-completions |
| --- | --- | --- |
| (a) 평문 응답 | 통과 | 통과 |
| (b) `.entity(Probe.class)` 구조화 출력 | 통과 | 통과 |
| (c) `@Tool` 호출 | 통과 | 통과 |
| (d) `ChatClientAgent.of(client, Probe.class)` | 통과 | 통과 |
| (e) `ModelGraphAgent` + `ToolCallLoop` + 도구 | 통과 | 통과 |

- 확정한 설정은 `chat.api=responses`, `base-url=http://localhost:8317/v1`, 모델 `gpt-6-luna`예요.
- **모델 선택에서 생긴 함정.** `/v1/models` 목록에 있다고 해서 모두 쓸 수 있는 건 아니었어요.
  - `gpt-6.1-sol`은 "not supported when using Codex with a ChatGPT account"로 거절됐어요. `gpt-6*-sol`, `astra`, `terra` 계열은 "unknown provider"가 났어요.
  - 실제로 응답한 모델은 `gpt-6-luna`, `gpt-5.6-luna`, `gpt-5.6-terra`, `codex-auto-review`였어요.
  - 모델을 바꾸고 싶으면 `.env`의 `EXPENSE_AGENT_MODEL`만 고치면 돼요. 다만 셸에 같은 이름의 환경 변수가 남아 있으면 그 값이 우선이에요. 실제로 셸에 옛 값이 남아 있어서 실패한 적이 있었어요.
- **키가 없을 때.** `CLIPROXY_API_KEY=`(빈 값)으로 실행하면 `401 "Missing API key"`로 실패하는 것을 확인했어요.

## 실무 함정

- **비밀값은 환경 변수나 git에서 제외한 `.env`에만 둬요.** 이 프로젝트의 `.gitignore`는 `.env`와 `*.env`를 제외해요. 키를 채팅이나 이슈에 붙여 넣었다면 노출된 것으로 보고 다시 발급하는 게 안전해요.
- **Testcontainers와 Colima.** Colima는 `/var/run/docker.sock`을 만들지 않아서 Testcontainers가 Docker를 찾지 못해요. 이 프로젝트는 Gradle 테스트 태스크에서 Colima 소켓이 보이면 `DOCKER_HOST`와 `TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE`를 넣어 줘요. Docker Desktop을 쓰면 이 분기는 실행되지 않아요.
- **이미지 태그는 고정해요.** 생성기 기본값인 `postgres:latest`는 언젠가 메이저 버전이 바뀌면 개발 DB가 갑자기 깨져요. `postgres:17`로 메이저 버전을 고정했어요.
- **사용자 전역 JDK를 건드리지 않아요.** JDK 25는 SDKMAN으로 설치만 하고 기본값으로 지정하지 않았어요. 프로젝트는 `.sdkmanrc`와 Gradle toolchain으로 25를 써요. Gradle은 SDKMAN 설치 경로를 자동으로 찾아요.

## 직접 해볼 과제

1. `-Dspring.ai.openai.chat.api=chat-completions`로 `./gradlew llmTest`를 실행하고, 두 모드의 응답 시간 차이를 비교해 보세요.
2. `ModelConnectivityLlmTest`에 `Probe` 대신 `List<Probe>`를 받는 구조화 출력 테스트를 추가해 보세요. 힌트: `ParameterizedTypeReference`를 써요.
3. `.env`에서 모델을 `gpt-5.6-luna`로 바꾸고 스파이크를 다시 돌려 보세요.

## 확인 방법

```bash
./gradlew test                                        # 키·네트워크 없이 통과해야 해요
./gradlew llmTest --tests '*ModelConnectivityLlmTest' # .env 또는 환경 변수 필요
./gradlew bootRun                                     # compose.yaml의 PostgreSQL이 함께 떠요
curl -s localhost:8080/actuator/health                # {"status":"UP"}
```
