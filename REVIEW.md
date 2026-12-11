# 경비 신청 PR 리뷰

변경된 경로에 해당하는 규칙을 확인하세요. 규칙 위반은 변경 줄과 실제로 깨지는 동작을 짚고, 지적을 `[R-01]`처럼 규칙 ID로 시작합니다. 위험 점수는 경로와 변경 규모를 보고 정합니다. 권한, 판정, 승인 재시도, 체크포인트 변경은 점수와 관계없이 사람이 확인합니다.

## 규칙 / Rules

- **R-01** `policy/PolicyEvaluator.java`, `agent/ClaimAgentFactory.java`, `agent/ClaimMessages.java`: 판정은 코드가 내리고 지급 금액과 통화는 카드 승인 건에서 읽습니다. 영수증의 금액, 통화, 날짜는 카드 승인 건과 대조하는 데만 쓰고, 추출 모델에는 비교 기준인 카드 승인 값을 주지 않습니다. `PolicyEvaluatorTest`, `CardClaimApiTest`, `PromptInjectionTest`로 확인합니다.
- **R-02** `security/`, `card/`, `claim/`, `approval/`, `agent/tools/`, `assistant/`: 인증된 호출자 기준으로 조회와 변경 범위를 제한합니다. 카드 승인 내역은 카드사만 등록하고, 직원은 자기 건만 조회하거나 신청하며, 팀장은 직속 부하의 건만 결정합니다. 모델이 보낸 사용자 ID를 권한 근거로 쓰지 않습니다. `SecurityConfigTest`, `CardFeedApiTest`, `CardClaimApiTest`, `ApprovalAuthorizationTest`, `CallerIdentityTest`, `AssistantToolsAuthorizationTest`로 확인합니다.
- **R-03** `card/`, `claim/`, `domain/`, `src/main/resources/db/migration/`: 승인번호 재전송은 같은 내용이면 기존 행을 반환하고, 다른 내용이면 409로 거절합니다. 카드 승인 건당 살아 있는 신청 하나를 DB에서 보장합니다. `NEEDS_INFO`와 `CANCELLED`만 이 제약에서 제외합니다. `CardFeedApiTest`, `CardClaimApiTest`와 `V7__card_transaction.sql`로 확인합니다.
- **R-04** `approval/ApprovalService.java`, `claim/ClaimService.java`, `domain/ClaimRepository.java`, `payment/`, `agent/ClaimAgentFactory.java`: 결정과 재시도는 상태를 먼저 선점합니다. 팀장 재시도에는 저장된 결정을 쓰고, 반려 건은 지급하지 않습니다. 같은 실행 ID로 지급을 중복 접수하지 않으며, 이미 지급한 건은 재실행 없이 결과만 맞춥니다. `ApprovalConcurrencyTest`, `ApprovalRetryTest`, `ClaimRetryTest`, `PaymentIdempotencyTest`로 확인합니다.
- **R-05** `agent/ClaimAgentFactory.java`, `agent/JdbcCheckpointStore.java`, `src/main/resources/db/migration/`: 저장된 체크포인트의 노드 이름과 상태 형식을 바꾸면 기존 대기 건을 재개할 수 있는지 확인합니다. 재개를 지원하지 않는 변경은 기존 신청과 체크포인트를 어떻게 처리할지 마이그레이션에 명시합니다. `JdbcCheckpointStoreTest`, `ApprovalFlowTest`를 확인하고, 저장 형식이나 스키마가 바뀌면 이전 버전 데이터로 업그레이드 경로도 검증합니다.
- **R-06** `agent/ClaimAgentFactory.java`, `agent/review/`, `agent/tools/`, `src/main/resources/prompts/`: 각 모델에는 맡은 작업에 필요한 도구만 줍니다. 정책 검토 의견은 참고용이며, 검토 모델이 실패하거나 시간 초과해도 필수 승인 질문은 남아야 합니다. JSON 객체로 읽히지 않는 응답은 같은 프롬프트로 한 번만 다시 요청하고, 재시도 인터셉터는 감사 기록보다 바깥에 둡니다. 프롬프트나 `ExtractedExpense`를 바꾸면 추출 프롬프트 버전이 바뀌므로 평가를 다시 돌려 보고서의 버전과 함께 결과를 남깁니다. `LeastPrivilegeTest`, `ParallelReviewTest`, `RequiredBranchesPolicyTest`, `StructuredOutputRetryTest`로 확인합니다.
- **R-07** `observability/`, `claim/`, `approval/`, `agent/`: 카드번호 원문을 모델 입력, 응답, 로그, 감사 이벤트나 체크포인트에 남기지 않습니다. 마스킹 위치를 옮기면 일반 신청과 SSE 신청, 팀장 승인 경로를 모두 확인합니다. `PiiMaskingTest`, `PiiMaskerTest`, `ParallelReviewTest`를 기준으로 삼습니다.
- **R-08** `src/main/resources/application.yml`의 `spring.ai.openai.timeout`, `max-retries`, `app.llm.claim-token-budget`, `observability/AuditTrailFeature.java`, `observability/ClaimMetrics.java`: 모델 요청의 제한 시간과 재시도 횟수를 바꾸면 근거(지연 분포)를 주석에 적고, 재시도가 끝까지 꺼지지 않았는지 확인합니다. 토큰은 감사 기록의 `MODEL_CALLED` 한 행이 유일한 원천이고, 신청 건당 토큰은 모델 작업이 끝나는 `complete`와 `pending`에서 한 번만 기록합니다. `ModelRetryTest`, `ClaimMetricsTest`, `AuditTrailTest`로 확인합니다.

`policy/`처럼 `src/main/java/dev/pgkim/expense/` 아래 상대 경로로 표기한 항목은 해당 패키지를 뜻합니다.

## 검사 / Checks

- CI 기준: `./gradlew test --console=plain`. JDK 25를 사용하고, DB 통합 테스트에는 Docker가 필요합니다. 이 명령은 실제 모델을 호출하는 `llm` 태그를 제외합니다. 설정은 [CI](.github/workflows/ci.yml)와 [Gradle](build.gradle.kts)에 있습니다.
- 로컬 리뷰: 변경과 관련된 규칙의 테스트를 `--tests`로 고릅니다. 예: `./gradlew test --console=plain --tests '*PolicyEvaluatorTest' --tests '*CardClaimApiTest'`. 실행하지 않았거나 실패한 검사는 리뷰에 그대로 적습니다.
- 모델 출력 품질을 확인할 때만 실제 모델 평가를 별도로 실행합니다. 명령과 실행 환경은 [README의 테스트 항목](README.md#테스트)을 참고하세요.

## 위험 경로 / Risky paths

- 수집 범위에 점수 기반 위험 경로가 없습니다. 위 규칙의 경로는 리뷰 대상입니다.

## 있었던 일 / History

- 수집 범위에 해당하는 GitHub PR이 없습니다.

## 근거 / Source

PR Review Lite의 `review-md`로 `pgkim42/spring-aiagent`의 열린 PR 전체와 최근 30일 안에 업데이트된 닫힌 PR을 조회했습니다. 결과는 0건입니다.
