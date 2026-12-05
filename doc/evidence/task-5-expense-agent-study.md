# Task 5 evidence: 사람 승인, JDBC 체크포인트, 승인 API

- 구현 분담: Stage5Store(V2, JdbcCheckpointStore, 저장소 테스트), Stage5Flow(ClaimAgentFactory, 인터럽트 분기, ClaimService, approval 패키지, http), Stage5Tests(승인 흐름·권한·동시성 테스트, 노트 04).
- 1차 검증: `./gradlew test` → BUILD SUCCESSFUL. `--rerun`으로 한 번 더 돌려도 통과했다.
  - `JdbcCheckpointStoreTest` 3/3: 없는 키는 null을 돌려준다. 실제 interrupt 그래프로 저장한 뒤 새 store와 새 agent로 재개된다. 재개 후에도 프롬프트 수는 1로 유지된다. 완료되면 행이 삭제되고, 두 번 저장해도 행은 1개다.
  - `ApprovalFlowTest` 3/3: 신청은 PENDING_APPROVAL이고 체크포인트 행이 생긴다. 승인하면 APPROVED가 되고 행이 삭제된다. 반려하면 REJECTED다. 새 factory와 store로 재개해도 APPROVED이고 프롬프트 수가 늘지 않는다.
  - `ApprovalAuthorizationTest` 5/5: dave가 alice 건을 승인하면 404, carol은 403, bob이 자기 건을 승인하면 403이다. dave의 목록에는 bob 건만 있고 alice 건은 없다. dave가 bob 건을 승인하면 200이고, 없는 id는 404다.
  - `ApprovalConcurrencyTest` 1/1: CountDownLatch 시작 게이트로 두 요청을 동시에 보내면 결과는 정확히 {200, 409}다.
- 실제 표면 1차(bootRun): alice가 "스시오마카세 청담 240,000원"을 신청하면 PENDING_APPROVAL이고 승인 질문이 채워진다. bootRun을 종료하고 다시 실행해도 bob의 `/api/approvals`에 그 건이 보이고, 승인하면 APPROVED다(재시작 후 재개 확인).
  - **결함 발견**: dave의 승인 요청과 bob의 두 번째 승인 요청이 404·409가 아니라 403으로 응답했다. 원인은 `ResponseStatusException`이 서블릿 오류 디스패치(`/error`)로 넘어가는데 `anyRequest().denyAll()`이 이를 막은 것이다. MockMvc는 오류 디스패치를 하지 않아서 테스트로는 드러나지 않았다.
- 수정: SecurityConfig에서 `/error`를 permitAll로 열고, 실제 HTTP로 확인하는 `ErrorDispatchHttpTest`(RANDOM_PORT + RestClient)를 추가했다.
  - 수정을 되돌린 상태로 돌리면 `expected: 404 but was: 403`으로 실패한다. 테스트가 이 결함을 잡는다는 것을 확인했다.
  - 수정을 넣고 `./gradlew test`를 돌리면 15개 클래스가 모두 통과한다.
- 실제 표면 2차(bootRun): 이미 승인한 건을 다시 승인하면 409, dave가 alice 건을 승인하면 404, bob이 반려하면 REJECTED다.
- 미검증: 없음.
