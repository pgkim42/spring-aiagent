# F1 evidence: 계획 준수 감사

HEAD `e3e78f9` 기준으로 오케스트레이터가 직접 명령을 실행해 대조했다.

## 계획서가 지정한 검사

| 항목 | 명령 | 결과 |
| --- | --- | --- |
| `@Tool` 메서드에 직원·신청자·사용자 인자 없음 | `grep -rn -A3 "@Tool" agent/tools/ assistant/`와 시그니처 추출 | 통과. 6개 도구의 인자는 `days`, `name`, `category`, `status`, `claimId`, `ToolContext`뿐이다. 신원은 모두 `ExecutionContext ... requireAttribute(AgentAttributes.CALLER)`로 읽는다. |
| Clock 없는 `now()` 없음 | `grep -rnE '(LocalDateTime\|LocalDate\|Instant\|ZonedDateTime\|OffsetDateTime)\.now\(\)' src` | 통과(0건). `.now(`는 모두 `clock`을 인자로 받는다. |
| `git log -p`에 키와 `.env` 없음 | `.env`의 키 값을 `git log -p --all`에서 `grep -cF`, `git log --all --name-only`에서 `.env` 검색 | 통과. 키 0건, `.env`는 커밋된 적 없음 |
| Flyway V1~V5만 존재 | `ls src/main/resources/db/migration` | 통과. V1 core_schema, V2 agent_checkpoint, V3 payment_request, V4 agent_audit_event, V5 ai_session. stage 10은 마이그레이션을 추가하지 않았다. |
| 원격 저장소 없음 | `git remote -v \| wc -l` | 통과(0) |

## Must have

- **버전 관리**: `build.gradle.kts`의 `val springAiAgentVersion = "0.8.0"` 한 곳에서 agent, checkpoint, session, test 네 모듈 버전을 관리한다.
- **비밀값**: `application.yml`은 `${CLIPROXY_API_KEY:}`와 `${EXPENSE_AGENT_MODEL:}`만 참조한다. `git ls-files`에 `.env`, `build/`, `.gradle/`, `checkpoints/`, IDE 파일이 없다.
- **판정의 결정성**:
  - `ClaimAgentFactory`의 `evaluate`는 `PolicyEvaluator`만 호출한다.
  - `PolicyNotes`는 저장(`REVIEW_NOTES`), 승인 질문 문장(`question(...)`), 결과 레코드의 `reviewNotes`에만 쓰인다. 216행 주석에 그 이유가 적혀 있다.
  - `ParallelReviewTest`는 검토 에이전트가 실패해도 판정과 지급이 그대로라는 것을 확인한다.
- **Clock**: 위 grep 결과와 같다. 테스트는 `TestClockConfiguration`(2026-12-05T10:00 Asia/Seoul)을 쓴다.
- **학습 노트**: 00~09 모두 다섯 섹션을 갖췄다(각 5/5). 직접 해볼 과제는 노트마다 3~4개다.
- **http 파일**: `http/claims.http`(요청 5개), `approvals.http`(5개), `assistant.http`(2개). API가 있는 단계를 모두 덮는다.
- **증거**: `doc/evidence/task-1`~`task-11`이 모두 있다.

## Must NOT have

- **범위 밖 기능**: 웹 UI, OCR, 환율, 실제 ERP, 에스컬레이션, A2A, Kotlin 코드, 배포, OAuth, 분산 추적은 없다. `src`에 `.kt` 파일이 없고, 결제는 `FakeErpClient`다.
- **LLM 출력이 판정에 영향을 주는 코드**: 없다(위 판정의 결정성 참고).
- **도구 인자로 신원 받기**: 없다(위 표 참고).
- **기본 테스트의 모델·네트워크 호출과 sleep**:
  - `build.gradle.kts`의 `test`는 `excludeTags("llm")`다. 실제 모델 테스트 두 클래스(`ModelConnectivityLlmTest`, `ExtractionEvalLlmTest`)는 `@Tag("llm")`이다.
  - `grep -rnE 'Thread\.sleep|TimeUnit\.[A-Z]+\.sleep|Awaitility' src/test/java`는 0건이다.
- **이중 구현**:
  - 예전 최상위 `ModelGraphAgent` 구성은 삭제됐다. `ClaimAgentConfig`는 `factory.create(checkpointStore)`를 위임하는 빈 하나다.
  - `ModelGraphAgent`는 이제 서브에이전트 두 개(extract, policy reviewer)로만 쓰인다.
  - `ChatClientAgent`는 도우미(`AssistantAgentConfig`)에만 남았고, 신청 흐름과는 별개 기능이다.
- **원격 push, 원격 추가, 금지 파일 커밋**: 없다.
- **CLIProxyAPI 설정 파일 접근**: `src`에 없다. 이번 세션에서 그 파일을 읽지 않았다.

## 반복 한도(계획 제안값)

최상위 `MAX_ITERATIONS = 60`, 정책 검토 서브에이전트는 `REVIEWER_MAX_ITERATIONS = 10`(FORKED 컨텍스트 속성), 병렬 검토 타임아웃은 30초로, 모두 계획과 같다.

## 결론

F1 통과. 계획 위반은 없다.
