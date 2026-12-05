# 학습 노트 색인

노트는 번호 순서대로 읽는 것을 권장합니다. 앞 단계 코드가 다음 단계에서 바뀌기 때문에, 각 노트를 읽을 때는 해당 커밋을 `git checkout`해서 코드와 함께 보세요. 실행 방법과 전체 구조는 [프로젝트 README](../../README.md)에 있습니다.

| 노트 | 주제 | 핵심 개념 | 커밋 |
| --- | --- | --- | --- |
| [00](00-setup.md) | 개발 환경과 모델 연결 | JDK 25, CLIProxyAPI, Responses와 Chat Completions 모드, `llm` 태그 분리 | `7060b7e` |
| [01](01-domain-and-rules.md) | 도메인 모델과 정책 규칙 | Flyway, JdbcClient, 결정적 `PolicyEvaluator`, HTTP Basic | `f60cfed` |
| [02](02-chatclient-agent.md) | ChatClientAgent로 영수증 추출 | 구조화 출력, 프롬프트 템플릿, 스크립트 모델 테스트, 고정 Clock | `010150e` |
| [03](03-model-graph-agent.md) | ModelGraphAgent | 노드와 엣지, 도구 호출 루프, `CALLER` 속성, 반복 한도, 프롬프트 인젝션 | `8e4a9f8` |
| [04](04-human-in-the-loop.md) | 사람 승인 | interrupt/resume, `JdbcCheckpointStore`, 승인 권한, 상태 전이 | `0254453` |
| [05](05-idempotency.md) | 멱등 결제 | run id 멱등 키, `ON CONFLICT`, 재개 시 부작용 중복 방지 | `751b2b1` |
| [06](06-features-and-streaming.md) | 운영 기능 | PII 마스킹 인터셉터, 감사 추적, 메트릭, SSE | `6462acf` |
| [07](07-session-assistant.md) | 세션 기반 도우미 | `SessionFeature`, JDBC 세션, 세션 압축, 본인 범위 도구 | `d5d8def` |
| [08](08-evaluation.md) | 실제 모델 평가 | 평가셋, 필드별 정확도, 게이트, 기준선 | `aa7fbaa` |
| [09](09-multi-agent.md) | 멀티 에이전트 | 모델 없는 `GraphAgent`, 서브에이전트, 병렬 노드, `SelectionPolicy`, 최소 권한 | `fca6be5` |

## 권장 학습 순서

1. **기초(00~02)**: 모델 연결을 확인하고, LLM이 판정하지 않는 구조(추출은 모델, 판정은 코드)를 먼저 이해합니다.
2. **에이전트 그래프(03)**: 도구와 신원 처리, 반복 한도를 익힙니다. 이후 노트가 모두 이 그래프를 확장합니다.
3. **장기 실행과 부작용(04~05)**: 멈췄다 다시 시작하는 에이전트와, 다시 실행돼도 한 번만 일어나야 하는 부작용을 함께 봅니다.
4. **운영(06)**: 마스킹, 감사, 메트릭을 인터셉터와 기능(Feature)으로 붙이는 방법을 봅니다.
5. **대화와 평가(07~08)**: 세션 기억을 붙인 도우미와, 실제 모델 품질을 숫자로 재는 방법을 봅니다. 08은 `./gradlew llmTest`가 필요합니다.
6. **재구성(09)**: 앞에서 만든 조각을 `GraphAgent` 아래 서브에이전트로 다시 묶고, 08의 평가로 전후를 비교합니다.

## 변형 과제 모음

각 노트의 `직접 해볼 과제` 섹션을 한곳에 모았습니다. 과제를 하기 전에 `./gradlew test`가 통과하는 상태에서 시작하세요.

### 00. 개발 환경과 모델 연결
1. `-Dspring.ai.openai.chat.api=chat-completions`로 `./gradlew llmTest`를 실행하고, 두 모드의 응답 시간 차이를 비교해 보세요.
2. `ModelConnectivityLlmTest`에 `Probe` 대신 `List<Probe>`를 받는 구조화 출력 테스트를 추가해 보세요.
3. `.env`의 모델을 `gpt-5.6-luna`로 바꾸고 스파이크를 다시 돌려 보세요.

### 01. 도메인 모델과 정책 규칙
1. `PolicyEvaluator`의 규칙 순서를 바꿔서 어떤 테스트가 깨지는지 확인해 보세요.
2. `/actuator/info`를 직원에게 열고 `SecurityConfigTest`에 검증 테스트를 추가해 보세요.
3. 새 직원 `erin`(팀장 carol)을 시드와 `SecurityConfig`에 추가해 보세요.

### 02. ChatClientAgent로 영수증 추출
1. `prompts/extract-system.st`의 규칙 문구를 바꾸고 실제 모델로 결과 차이를 확인해 보세요.
2. 모델이 잘못된 JSON을 돌려주는 경우를 테스트로 추가하고 의도한 응답으로 고쳐 보세요.
3. 기준일을 바꿔 같은 영수증이 다른 판정을 받는 케이스(예: 제출 기한 초과)를 만들어 보세요.

### 03. ModelGraphAgent
1. `ClaimHistoryTools`에 `employeeId` 파라미터를 일부러 추가하고 `CallerIdentityTest`가 어디서 깨지는지 확인해 보세요.
2. `MAX_ITERATIONS`를 낮춰 정상 청구가 통과하는 최소값을 찾아보세요.
3. "금액이 0 이하면 바로 `finish`" 엣지 조건을 순수 함수로 추가해 보세요.
4. 도구 하나를 서브에이전트로 옮기면 대화 공유가 어떻게 달라지는지 프롬프트 기록으로 비교해 보세요.

### 04. 사람 승인
1. DECIDING 건을 같은 팀장이 재시도하는 경로를 추가해 보세요.
2. FAILED 건을 다시 실행하는 재시도 API를 추가해 보세요.
3. 오래 대기한 건을 상위 팀장에게 넘기는 에스컬레이션 스케줄러를 추가해 보세요.

### 05. 멱등 결제
1. 결제 요청과 상태 변경을 outbox 테이블로 묶고 별도 워커가 전송하게 바꿔 보세요.
2. 같은 키에 다른 금액이 오면 충돌 오류를 내도록 `FakeErpClient`를 바꿔 보세요.
3. 결제 직후 크래시를 주입하고 DECIDING 복구 경로를 검증해 보세요.

### 06. 운영 기능
1. `PiiMasker`에 여권번호나 계좌번호 형식을 추가해 보세요.
2. `GET /api/claims/{id}/audit` 엔드포인트와 권한 규칙을 만들어 보세요.
3. 스트림 도중 클라이언트가 끊기는 통합 테스트를 만들어 보세요.
4. 스트림 소비를 주입받은 `ExecutorService`로 실행하고 동시 접속 수를 제한해 보세요.

### 07. 세션 기반 도우미
1. `@Tool(requiresConfirmation = true)`로 취소 전에 사람 확인을 강제해 보세요.
2. 같은 세션의 동시 요청을 409 대신 직렬화하고 두 방식을 비교해 보세요.
3. `TurnCountTrigger`를 3으로 낮추고, 압축 뒤 프롬프트에 남는 메시지를 확인해 보세요.

### 08. 실제 모델 평가
1. 추출 프롬프트의 날짜 규칙을 지우고 `relative-date` 태그의 정확도 변화를 비교해 보세요.
2. `weekend`, `late-night` 케이스를 추가하고 보류용 평가셋으로 과적합 여부를 확인해 보세요.
3. 게이트로 둘 지표와 보고만 할 지표를 나누고, `-Deval.repeat=5`의 최소값을 근거로 기준을 정해 보세요.

### 09. 멀티 에이전트
1. `RequiredBranchesPolicy`에 선택 갈래(예: 가맹점 평판 검토)를 하나 더 추가해 보세요.
2. 정책 검토 갈래의 컨텍스트 전파를 `ISOLATED`로 바꾸고 `CALLER`·`MAX_ITERATIONS` 상속이 어떻게 달라지는지 확인해 보세요.
3. 정책 검토 갈래를 일부러 늦게 만들어 30초 타임아웃을 실제로 발동시키는 테스트를 만들어 보세요.
4. 승인이 필요한 건에만 정책 검토를 돌리는 조건부 분기를 만들고, eval로 지연과 토큰 변화를 비교해 보세요.
