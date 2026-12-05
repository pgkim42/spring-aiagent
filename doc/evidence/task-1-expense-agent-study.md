# Task 1 evidence: 골격, JDK 25, 모델 연결 스파이크

- JDK: `sdk install java 25.0.5.1+2-tem`(기본값 지정 질문에 `n`). `~/.sdkman/candidates/java/25.0.5.1+2-tem/bin/java -version` → `openjdk version "25.0.5.1" 2026-11-17 LTS`. 전역 기본(`current`)은 `21.0.6-librca` 그대로.
- Gradle toolchain: `./gradlew javaToolchains`가 `Eclipse Temurin JDK 25 (25.0.5.1+2-LTS)`를 감지.
- 생성: start.spring.io(Boot 4.2.0, Java 25, Gradle 9.9.3, Spring AI BOM 2.1.0). `git init` 완료. `.env`는 `git status`에 나타나지 않음(무시됨).
- Harness 수리 1회: 첫 `./gradlew test`가 `Could not find a valid Docker environment`로 실패. 원인은 Colima(`docker context` = colima, `/var/run/docker.sock` 없음). 테스트 태스크에 Colima 소켓 감지를 추가해 해결.
- `./gradlew test` → BUILD SUCCESSFUL, `ExpenseAgentApplicationTests` tests=1 failures=0(test 프로필, Testcontainers `postgres:17`).
- 모델 ID: `/v1/models` 200. 후보를 `/v1/responses`로 직접 확인. 응답 성공: `gpt-6-luna`, `gpt-5.6-luna`, `gpt-5.6-terra`, `codex-auto-review`. 실패: `gpt-6.1-sol`(400 not supported with ChatGPT account), 그 밖의 sol/astra/terra(400 unknown provider). `gpt-6-luna` 채택.
- 진단 기록: 첫 `llmTest`는 `gpt-6.1-sol` 때문에 5건 모두 400. 모델을 바꾼 뒤에도 셸에 남은 옛 환경 변수 때문에 한 번 더 실패. 환경 변수를 비우고 데몬을 재시작한 뒤 통과.
- `./gradlew llmTest`(responses, base-url `/v1`) → tests=5 failures=0. 시간: modelGraphAgentWithTools 3.3s, structuredOutput 2.0s, toolCalling 2.7s, chatClientAgentStructured 1.5s, plainText 1.3s.
- `./gradlew llmTest -Dspring.ai.openai.chat.api=chat-completions` → tests=5 failures=0(비교용).
- 실패 경로: `CLIPROXY_API_KEY= ./gradlew llmTest --tests '*plainText'` → `UnauthorizedException: 401: "Missing API key"`.
- 실제 표면: `./gradlew bootRun`(Docker Compose가 postgres-1 기동, Flyway 실행) 후 `curl -s localhost:8080/actuator/health` → `{"groups":["liveness","readiness"],"status":"UP"}`. 서비스는 종료함.
- 미검증: 없음.
