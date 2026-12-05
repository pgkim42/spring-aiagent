# F2 evidence: 독립 코드 품질 리뷰

- 리뷰어: 독립 서브에이전트(`reviewer`, F2Review). 범위는 `git diff 7060b7e..HEAD -- src build.gradle.kts`이고, 읽기 전용으로 진행해 gradle은 실행하지 않았다.
- 1차 판정: **request-changes**. 결정적 판정, 신원(CALLER), 테스트 결정성 불변식은 지켜졌지만 상태 처리 결함이 있었다.

## 발견과 처리

| # | 심각도 | 내용 | 처리 |
| --- | --- | --- | --- |
| F1 | major | 승인 resume이 실패하면 `DECIDING→PENDING_APPROVAL`로 되돌렸다. 그런데 체크포인트가 이미 `applyDecision`을 지났을 수 있어서, 다음 반려 결정이 읽히지 않고 `pay`가 다시 실행될 수 있었다(반려했는데 지급). | resume 실패 시 `DECIDING→FAILED`로 종결하고 WARN 로그와 FAILED 메트릭을 남긴다. 테스트: `ApprovalFailureTest.failedPaymentEndsAsFailedAndLaterRejectionIsConflict` |
| F2 | major | `failed()`가 상태와 관계없이 FAILED를 덮어썼다. 결제가 끝난 건도 FAILED가 될 수 있었고, 중복 검사가 FAILED를 제외해서 재신청하면 두 번 지급될 수 있었다. | `markFailed`는 RECEIVED 상태일 때만 바꾼다. `payment_request`가 있는 건은 상태와 관계없이 중복 후보에 넣는다. 테스트: `RepositoryIntegrationTest.markFailedOnlyChangesReceivedClaims`, `failedClaimWithPaymentStillCountsAsDuplicateCandidate` |
| F3 | major | 통화가 null이면 FOREIGN_CURRENCY로 승인 대기가 된다. 승인해도 `payment_request.currency not null` 제약 때문에 지급이 항상 실패했다. | 통화가 null이면 MISSING_FIELD로 처리해 NEEDS_INFO가 된다. 이제 도달할 수 없게 된 "통화 미상" 분기와 그 테스트(`nullCurrencyIsForeign`)는 삭제했다. 테스트: `PolicyEvaluatorTest.missingCurrencyNeedsInfo` |
| F4 | major | 팀장 코멘트가 마스킹되지 않은 채 `decision_comment`와 체크포인트에 저장됐다(PII 불변식 위반). | `decide`에서 `PiiMasker.mask`를 한 번 적용한다. `@Size(max=500)`와 `@Valid`를 추가했다. 테스트: `ApprovalFailureTest.managerCommentIsMaskedBeforeItIsStored` |
| F5 | minor | SSE 소비 중 예상하지 못한 RuntimeException이 나면 건이 RECEIVED에 남고 스트림이 열린 채로 있었다. | `catch (RuntimeException)`에서 로그를 남기고 FAILED로 바꾼 뒤 error 이벤트를 보낸다. |
| F6 | minor | 두 `@RestControllerAdvice` 중 어느 쪽이 먼저 적용되는지가 스캔 순서에 달려 있었다. | `AssistantExceptionHandler`에 `@Order(HIGHEST_PRECEDENCE)`를 붙였다. |
| F7 | minor | 승인 경로에서 결과 메트릭을 기록하지 않았다. | `ApprovalService`가 `recordOutcome`을 호출한다. |
| F8 | minor | 실패한 도구·모델 호출이 감사 로그에 남지 않았다. | `TOOL_FAILED`/`MODEL_FAILED`를 남긴다. detail에는 예외 클래스명만 넣고 예외는 다시 던진다. |
| F9 | nit | 마스킹 인터셉터의 Javadoc이 실제보다 넓은 범위를 약속했다. | Javadoc을 UserMessage 마스킹으로 바로잡았다. |
| F10 | nit | `ClaimDecision.approvalQuestion`이 쓰이지 않는 필드였다. | 필드와 호출부를 삭제했다. |
| 기타 | nit | 테스트 입력에 `Math.random()`이 쓰였다. | 시퀀스로 대체했다. |

- 수정 분담: F2Fixes 서브에이전트가 고쳤다. 오케스트레이터는 기존 테스트 `nullCurrencyIsForeign`이 새 계약과 충돌해 실패한 것을 확인하고 삭제했다. 이 테스트가 단언하던 "null 통화 = 외화" 동작이 리뷰 F3의 원인이었다.
- 검증: `./gradlew test` → BUILD SUCCESSFUL, 28개 클래스 모두 failures=0 errors=0(`ApprovalFailureTest` 2, `RepositoryIntegrationTest` 7, `PolicyEvaluatorTest` 38 포함).
- 커밋: `ee100f3 fix(final-F2): address independent review findings`
- 실제 표면 확인(F3 재실행 중):
  - 체크포인트가 없는 옛 개발 데이터 건(`fb765fa5`, stage 3~4 시기에 생성)을 bob이 승인하면 502가 나온다. 건은 PENDING_APPROVAL로 돌아가지 않고 FAILED로 종결되며, `payment_request`는 0행이다. 서버 로그에는 `approval resume failed, claim … marked FAILED` WARN이 남는다.
- 리뷰가 지적했지만 남긴 것:
  - SSE에서 `pay` 이후 클라이언트가 끊기면 run을 취소한다. 지금은 `markFailed`가 RECEIVED만 바꾸므로 지급 완료 건이 FAILED가 되지는 않는다. 다만 상태가 RECEIVED로 남을 수 있다. 스트림 취소 구조를 다시 설계하는 일은 범위 밖으로 남겼다.
  - FAILED·DECIDING 건을 재시도하는 API는 없다(노트 04 과제 1, 2).
- 노트 반영: 노트 04의 "실무 함정"은 예전 롤백 동작을 권장하고 있었다. 왜 롤백하면 안 되는지 설명하는 내용으로 고쳤다.
- 죽은 코드: 3·4단계의 최상위 에이전트 구성은 남아 있지 않다고 리뷰어가 확인했다. 남아 있던 것은 F10 필드 하나였다.
- sleep 검사: `src/test`에 `Thread.sleep`, Awaitility, 고정 대기가 없다.
