# 법인카드 경비 정산 에이전트

Spring AI 2.1과 [spring-ai-agent](https://github.com/spring-projects-experimental/spring-ai-agent) 0.8로 "돈이 오가는 업무 에이전트"를 처음부터 끝까지 만들어 보는 학습 프로젝트입니다.

직원이 영수증 텍스트를 올리면 에이전트가 금액, 가맹점, 일시, 카테고리, 참석자를 추출합니다. 판정은 LLM이 아니라 회사 규정을 코드로 옮긴 `PolicyEvaluator`가 내립니다. 한도 안의 건은 바로 지급하고 한도를 넘는 건은 팀장 승인을 기다리며 멈췄다가 승인되면 이어서 지급합니다.

**왜 이 예제인가.** 경비 정산은 작지만 실무 에이전트가 부딪히는 문제가 거의 다 들어 있습니다. 모델 출력은 믿을 수 없고 사람이 중간에 끼어듭니다. 서버가 재시작돼도 승인 대기는 이어져야 하며 결제는 정확히 한 번만 일어나야 합니다. 카드번호 같은 개인정보는 저장되거나 모델로 나가면 안 됩니다. 이 저장소는 그 문제를 단계별 커밋과 학습 노트로 하나씩 풀어 갑니다.

**배우는 것**

- `ChatClientAgent` → `ModelGraphAgent` → `GraphAgent`로 에이전트 구조를 한 단계씩 바꾸기
- LLM은 추출만 하고 판정·권한은 결정적 코드가 맡는 설계, 호출자 신원은 도구 인자가 아니라 실행 컨텍스트(`CALLER`)에서만 읽기
- 사람 승인(interrupt/resume)과 JDBC 체크포인트, 멱등 결제
- PII 마스킹, 감사 추적, 메트릭, SSE 진행 스트리밍
- 세션 기반 대화형 도우미, 실제 모델 평가 하네스, 병렬 서브에이전트와 장애 격리

## 빠른 시작

준비물은 JDK 25, Docker(Docker Desktop 또는 Colima), OpenAI 호환 모델 엔드포인트입니다. 자세한 설명은 [실행 방법](#실행-방법)에 있습니다.

```bash
cp .env.example .env        # 키와 모델 이름을 채웁니다
set -a && . ./.env && set +a
./gradlew bootRun           # PostgreSQL 17 컨테이너도 함께 뜹니다
```

브라우저에서 <http://localhost:8080/>을 열고 alice / `pass`로 로그인합니다. 샘플 영수증 버튼을 눌러 신청하고 bob으로 다시 로그인해 승인함에서 승인해 보세요. 화면 사용법은 [화면으로 써 보기](#화면으로-써-보기)에 있습니다.

## 최종 구조

```mermaid
flowchart LR
    API["POST /api/claims"] --> G
    subgraph G["GraphAgent (모델 없음)"]
        accept --> extract["extract<br/>ModelGraphAgent 서브에이전트<br/>도구: lookupMerchant, findMyRecentClaims"]
        extract --> keep
        keep --> duplicate["duplicate<br/>중복 검사(결정적)"]
        duplicate --> evaluate["evaluate<br/>PolicyEvaluator(결정적)"]
        evaluate -->|AUTO_APPROVE| pay
        evaluate -->|NEEDS_APPROVAL| review
        subgraph review["review (parallel, 30초)"]
            policy["review[policy]<br/>정책 검토 서브에이전트(선택)<br/>도구: lookupPolicy"]
            question["review[question]<br/>승인 질문(필수, 결정적)"]
        end
        review --> prepareApproval --> managerApproval["managerApproval<br/>interrupt"]
        managerApproval -->|승인| pay["pay<br/>FakeErpClient, 멱등 키 = run id"]
        managerApproval -->|반려| finish
        evaluate -->|NEEDS_INFO / REJECT| finish
        pay --> finish
    end
    managerApproval -. 체크포인트 .-> DB[(PostgreSQL<br/>agent_checkpoint)]
    APR["POST /api/approvals/{id}"] -. resume .-> managerApproval
```

`ClaimAgentFactory`가 그래프를 조립합니다. 정책 검토는 판정이 승인 필요(`NEEDS_APPROVAL`)일 때만 돕니다. 자동으로 처리되는 건은 검토 의견을 읽을 사람이 없으므로 추출 에이전트만 모델을 씁니다. 검토 의견(`reviewNotes`)은 승인 질문에 참고용으로만 붙고 판정에는 쓰이지 않습니다. 정책 검토가 실패하거나 30초 안에 끝나지 않으면 그 갈래만 빠지고, 팀장은 결정적 코드가 만든 승인 질문만으로 판단합니다.

## 실행 방법

### 준비물

- **JDK 25**: `.sdkmanrc`에 `java=25.0.5.1+2-tem`이 있습니다. SDKMAN을 쓰면 `sdk env install` 후 `sdk env`로 맞춥니다.
- **Docker**: Docker Desktop이나 Colima. `bootRun`은 Spring Boot Docker Compose 지원으로 `compose.yaml`의 PostgreSQL 17을 자동으로 띄웁니다. 테스트는 Testcontainers를 씁니다. Colima 소켓(`~/.colima/default/docker.sock`)은 `build.gradle.kts`가 자동으로 찾습니다.
- **OpenAI 호환 모델 엔드포인트**: OpenAI API 형식을 따르는 엔드포인트라면 무엇이든 씁니다. 기본값은 작성자가 쓴 로컬 프록시 [CLIProxyAPI](https://github.com/router-for-me/CLIProxyAPI)의 `http://localhost:8317/v1`(Responses API)입니다. 아래 [모델 엔드포인트 바꾸기](#모델-엔드포인트-바꾸기)처럼 환경 변수로 바꿉니다.

### 환경 변수

프로젝트 루트에 `.env`를 만듭니다(`.env.example`을 복사하면 됩니다). 이 파일은 git에서 제외됩니다. 키는 절대 커밋하지 마세요.

```dotenv
CLIPROXY_API_KEY=발급받은-키
EXPENSE_AGENT_MODEL=gpt-6-luna
```

`CLIPROXY_API_KEY`는 이름과 달리 어떤 엔드포인트의 API 키든 넣는 자리입니다(`spring.ai.openai.api-key`로 연결됩니다). `EXPENSE_AGENT_MODEL`의 `gpt-6-luna`는 작성자 환경의 예시 값이므로, 쓰는 엔드포인트가 제공하는 모델 이름으로 바꾸세요.

### 모델 엔드포인트 바꾸기

모델 연결은 `src/main/resources/application.yml`의 `spring.ai.openai.*` 설정이 정합니다. 코드를 고치지 않고 `.env`에 Spring Boot 환경 변수를 더해 덮어쓸 수 있습니다.

| 환경 변수 | 설정 키 | 기본값 | 용도 |
| --- | --- | --- | --- |
| `SPRING_AI_OPENAI_BASE_URL` | `spring.ai.openai.base-url` | `http://localhost:8317/v1` | 엔드포인트 주소(`/v1`까지 포함) |
| `CLIPROXY_API_KEY` | `spring.ai.openai.api-key` | 없음 | API 키 |
| `EXPENSE_AGENT_MODEL` | `spring.ai.openai.chat.model`, `spring.ai.openai.responses.model` | 없음 | 모델 이름 |
| `SPRING_AI_OPENAI_CHAT_API` | `spring.ai.openai.chat.api` | `responses` | `responses` 또는 `chat-completions`. 엔드포인트가 Responses API를 지원하지 않으면 `chat-completions`로 바꿉니다. |

```dotenv
# 예: 다른 OpenAI 호환 엔드포인트를 Chat Completions 모드로 쓰기
SPRING_AI_OPENAI_BASE_URL=https://example.com/v1
SPRING_AI_OPENAI_CHAT_API=chat-completions
CLIPROXY_API_KEY=발급받은-키
EXPENSE_AGENT_MODEL=사용할-모델-이름
```

`./gradlew llmTest`도 같은 `.env`를 읽습니다. 작성자는 CLIProxyAPI와 `gpt-6-luna`로만 실행해 보았습니다(두 API 모드 모두). 다른 엔드포인트와 모델에서는 도구 호출과 구조화 출력의 품질이 다를 수 있으니, 바꾼 뒤에는 `ModelConnectivityLlmTest`로 먼저 연결을 확인하세요.

### 서버 실행

```bash
set -a && . ./.env && set +a
./gradlew bootRun
curl -s localhost:8080/actuator/health   # {"status":"UP"...}
```

사용자는 메모리에 있습니다. 비밀번호는 모두 `pass`입니다.

| 사용자 | 역할 | 팀장 |
| --- | --- | --- |
| alice | EMPLOYEE | bob |
| carol | EMPLOYEE | bob |
| bob | MANAGER | dave |
| dave | MANAGER | 없음 |

### 화면으로 써 보기

서버를 띄운 뒤 브라우저에서 <http://localhost:8080/>을 엽니다. 콘솔 없이 클릭만으로 전체 흐름을 따라갈 수 있습니다.

1. alice로 로그인합니다. **내 신청** 탭에서 샘플 버튼(택시, 고액 회식, 참석자 없는 식사, 카드번호 포함)을 누르고 신청합니다. "처리 과정 실시간으로 보기"를 켜 두면 SSE로 노드 진행, 도구 호출, 모델 출력이 흐릅니다.
2. 결과 패널에서 추출 값, 결정적 판정 사유, 정책 검토 에이전트 의견을 봅니다. 오른쪽 목록에서 지난 신청을 눌러 다시 볼 수 있습니다.
3. 로그아웃하고 bob으로 로그인합니다. **승인함** 탭(팀장에게만 보임)에서 고액 회식 건을 승인하거나 반려합니다.
4. 다시 alice로 로그인합니다. **도우미** 탭에서 "내 승인 대기 건 알려줘", "그 건 취소해 줘"처럼 대화합니다.
5. 처리가 실패했거나 멈춘 신청은 결과 패널에 **다시 시도** 버튼이 나옵니다. 팀장 결정 뒤에 멈춘 건은 팀장의 승인함 아래쪽 **멈춘 결정** 칸에 나오고, **같은 결정으로 다시 시도** 버튼으로 이어 갑니다.

화면은 `src/main/resources/static/`의 HTML/CSS/JS 세 파일입니다. 빌드 도구 없이 위 REST API만 HTTP Basic으로 부릅니다. 자격 증명은 그 브라우저 탭의 `sessionStorage`에만 둡니다.

요청 예시는 `http/claims.http`, `http/approvals.http`, `http/assistant.http`에 있습니다.

```bash
curl -s -u alice:pass -H 'content-type: application/json' \
  -d '{"receiptText":"카카오T 택시 2026-12-04 07:40 판교 출근 결제 21,600원"}' \
  localhost:8080/api/claims
```

## API

| 메서드와 경로 | 권한 | 설명 |
| --- | --- | --- |
| `GET /api/claims` | 로그인 사용자 | 최근 90일 동안 본인이 신청한 건의 요약 목록입니다(화면의 내 신청 목록). |
| `POST /api/claims` | 로그인 사용자 | 영수증 텍스트와 메모로 신청합니다. 결과는 PAID, PENDING_APPROVAL, NEEDS_INFO, REJECTED, FAILED 중 하나입니다. |
| `POST /api/claims/stream` | 로그인 사용자 | 같은 신청을 SSE로 받습니다. 노드 진행 이벤트가 흐르고 마지막에 결과가 옵니다. |
| `GET /api/claims/{id}` | 신청자 본인 | 신청을 조회합니다. 다른 사람의 건이면 404입니다. |
| `POST /api/claims/{id}/retry` | 신청자 본인 | 팀장 결정 전에 실패(FAILED)했거나, 처리 중(RECEIVED)인 채 5분 넘게 멈춘 신청을 다시 실행합니다. 체크포인트가 있으면 그 지점부터 이어 가고, 이미 지급까지 끝난 건은 다시 실행하지 않고 PAID로 맞춥니다. 대상이 아니면 409입니다. |
| `GET /api/approvals` | MANAGER | 직속 부하의 승인 대기 건 목록입니다. |
| `POST /api/approvals/{id}` | 해당 건의 팀장 | `{"approved":true/false,"comment":"..."}`로 승인하거나 반려합니다. 체크포인트에서 이어 실행합니다. 이미 처리된 건이면 409입니다. |
| `GET /api/approvals/stuck` | MANAGER | 내가 결정했는데 처리 도중 실패(FAILED)했거나 처리 중(DECIDING)인 건과 저장된 결정입니다(화면의 멈춘 결정 목록). |
| `POST /api/approvals/{id}/retry` | 결정한 팀장 | 내 결정이 실행에 전달되는 도중 실패(FAILED)했거나 처리 중(DECIDING)인 채 5분 넘게 멈춘 건을 **저장된 같은 결정으로** 이어 갑니다. 결정은 바꿀 수 없어서 반려한 건이 지급되지 않고, 결제 멱등 키 덕분에 두 번 지급되지도 않습니다. 대상이 아니면 409입니다. |
| `POST /api/assistant/messages` | 로그인 사용자 | `{"message":"..."}`를 보내면 세션 기반 도우미가 자기 신청을 조회하고 대기 건을 취소합니다. 같은 세션에 동시 요청이 오면 409입니다. |
| `GET /actuator/health` | 공개 | 헬스 체크 |
| `GET /actuator/metrics/**` | MANAGER | `gen_ai.client.token.usage`(토큰 사용량), `expense.claims.decided`(결과별 신청 수), `expense.claims.agent.duration`(에이전트 실행 시간)을 봅니다. |

오류는 `ProblemDetail`로 응답합니다. 예를 들어 `/problems/model-failure`, `/problems/agent-iteration-limit`(502), `/problems/session-busy`(409)가 있습니다.

## 테스트

| 명령 | 내용 |
| --- | --- |
| `./gradlew test` | 결정적 테스트만 돌립니다. 모델은 `TestModelConfiguration`의 스크립트 모델로 대체하고 시계는 2026-12-05T10:00 Asia/Seoul로 고정합니다. DB는 Testcontainers PostgreSQL입니다. 네트워크·LLM 호출과 sleep이 없고, `llm` 태그는 제외합니다. |
| `./gradlew llmTest` | `@Tag("llm")` 테스트만 실제 모델로 돌립니다. `.env`를 읽고 `-Deval.*`와 `-Dspring.ai.*` 시스템 속성을 넘깁니다. |
| `./gradlew llmTest --tests '*ExtractionEvalLlmTest'` | 57건 평가셋으로 추출과 판정 정확도를 잽니다(1회 약 7~8분, `-Deval.repeat=3`이면 약 23분). 보고서는 `build/reports/llm-eval/summary.md`에 생깁니다. `-Deval.repeat=3`, `-Deval.minAmountAccuracy=0.95` 같은 옵션이 있습니다. 평가셋의 정답 라벨은 `./gradlew test`의 `EvalDatasetLabelTest`가 규정 표와 맞는지 모델 없이 확인합니다. |
| `./gradlew llmTest --tests '*CordExtractionEvalLlmTest'` | 실제 인도네시아 영수증 95건([CORD v2](https://huggingface.co/datasets/naver-clova-ix/cord-v2), NAVER Clova, CC BY 4.0)의 OCR 텍스트로 금액 추출만 잽니다. 보고서는 `build/reports/llm-eval-cord/summary.md`에 생깁니다. 데이터는 `python3 scripts/build-cord-eval.py`로 다시 만들고, 정답 라벨은 `./gradlew test`의 `CordDatasetTest`가 모델 없이 확인합니다. |
| `./gradlew llmTest --tests '*ModelConnectivityLlmTest'` | 모델 연결 스파이크입니다. `-Dspring.ai.openai.chat.api=chat-completions`로 다른 API 모드도 확인할 수 있습니다. |

GitHub Actions(`.github/workflows/ci.yml`)가 `main` 푸시와 PR마다 `./gradlew test`를 돌립니다. 키나 모델 엔드포인트 없이 돌아가는 결정적 테스트만 실행하고, 실패하면 테스트 보고서를 아티팩트로 올립니다.

## 단계별 학습 경로

노트마다 `무엇을 배웠나`, `코드 위치`, `실무 함정`, `직접 해볼 과제`, `확인 방법` 섹션이 있습니다. `git checkout <커밋>`으로 각 단계의 코드를 볼 수 있습니다. 노트 색인과 변형 과제 모음은 [doc/learning/README.md](doc/learning/README.md)에 있습니다.

| 단계 | 주제 | 노트 | 커밋 | 검증 기록 |
| --- | --- | --- | --- | --- |
| 1 | 골격, JDK 25, 모델 연결 스파이크 | [00](doc/learning/00-setup.md) | `4986849` | [task-1](doc/evidence/task-1-expense-agent-study.md) |
| 2 | 도메인, 스키마, 인증, 결정적 판정 규칙 | [01](doc/learning/01-domain-and-rules.md) | `5b6ffc6` | [task-2](doc/evidence/task-2-expense-agent-study.md) |
| 3 | `ChatClientAgent`로 영수증 추출, 신청 API | [02](doc/learning/02-chatclient-agent.md) | `dfe1250` | [task-3](doc/evidence/task-3-expense-agent-study.md) |
| 4 | `ModelGraphAgent`, 도구, 호출자 신원, 반복 한도 | [03](doc/learning/03-model-graph-agent.md) | `cd9e2d2` | [task-4](doc/evidence/task-4-expense-agent-study.md) |
| 5 | 사람 승인(interrupt/resume), JDBC 체크포인트 | [04](doc/learning/04-human-in-the-loop.md) | `84582af` | [task-5](doc/evidence/task-5-expense-agent-study.md) |
| 6 | 멱등 결제 | [05](doc/learning/05-idempotency.md) | `11d4d40` | [task-6](doc/evidence/task-6-expense-agent-study.md) |
| 7 | PII 마스킹, 감사 추적, 메트릭, SSE | [06](doc/learning/06-features-and-streaming.md) | `0dea71c` | [task-7](doc/evidence/task-7-expense-agent-study.md) |
| 8 | 세션 기반 대화형 도우미 | [07](doc/learning/07-session-assistant.md) | `ff0d503` | [task-8](doc/evidence/task-8-expense-agent-study.md) |
| 9 | 실제 모델 평가 하네스 | [08](doc/learning/08-evaluation.md) | `8715581` | [task-9](doc/evidence/task-9-expense-agent-study.md) |
| 10 | `GraphAgent` 멀티에이전트, 병렬 검토, 장애 격리 | [09](doc/learning/09-multi-agent.md) | `e10cb7c` | [task-10](doc/evidence/task-10-expense-agent-study.md) |

## 이 프로젝트가 일부러 하지 않은 것과 운영에 필요한 것

학습 범위를 좁히려고 빼 둔 항목입니다. 운영 서비스라면 아래 항목이 필요합니다.

- [ ] **OCR**: 영수증 이미지가 아니라 텍스트만 받습니다. 운영에서는 이미지 OCR이나 멀티모달 입력, 원본 보관이 필요합니다.
- [ ] **승인 기한 에스컬레이션**: 승인 대기 건은 기한 없이 멈춰 있습니다. 일정 시간이 지나면 상위 팀장에게 넘기는 스케줄러가 필요합니다.
- [ ] **분산 추적**: 감사 테이블과 Micrometer 메트릭만 있습니다. OpenTelemetry 추적으로 모델 호출과 노드 실행을 이어 보는 구성은 없습니다.
- [ ] **`requiresConfirmation`**: 도우미의 취소 확인은 시스템 프롬프트 지시에 의존합니다. 도구 수준의 확인(`@Tool(requiresConfirmation = true)`)으로 강제하지 않았습니다.
- [ ] **A2A 공개**: 에이전트를 A2A 등 외부 에이전트 프로토콜로 공개하지 않습니다.
- [ ] **다중 테넌트**: 회사 하나, 정책표 하나, 메모리 사용자만 다룹니다. 테넌트 격리, 실제 IdP 연동, 정책 버전 관리가 없습니다.
- [ ] **outbox와 자동 복구**: 결제 요청은 멱등 키로 중복만 막을 뿐 DB 상태 변경과 외부 호출을 outbox로 묶지 않았습니다. 멈추거나 실패한 건은 위의 재시도 API로 사람이 직접 이어 가야 합니다. 오래 멈춘 건을 찾아 자동으로 재시도하는 스케줄러는 없습니다.
- [ ] **병렬 검토 시간 초과의 실제 발동**: 30초 타임아웃의 선택 로직은 단위 테스트로만 확인했습니다. 실제 시간이 지나서 발동하는 경로는 검증하지 않았습니다.

## 저장소에 없는 것

`doc/evidence/`는 각 단계를 실행하며 남긴 검증 기록입니다. 기록에 나오는 작업 계획서와 진행 원장은 에이전트 작업 도구가 만든 내부 파일이라 공개하지 않았습니다.

## 라이선스

라이선스 파일을 두지 않았습니다. 학습 목적으로 읽고 로컬에서 실행해 보는 것은 자유롭게 하셔도 됩니다. 다만 라이선스가 없는 코드는 기본 저작권 규정을 따르므로 코드를 다른 프로젝트에 가져다 쓰거나 재배포하려면 먼저 작성자에게 문의해 주세요.
