# F4 evidence: 이상 상태 충실도

계획서 Success criteria 표의 IS 행마다 해당 증거 파일을 열었다. 주장된 관찰이 실제로 기록돼 있는지를 grep으로 대조했고, 패턴별 일치 건수는 1 이상이었다.

| IS | 주장 | 확인한 기록 | 결과 |
| --- | --- | --- | --- |
| IS-1 | 영수증부터 지급까지 REST로 끝까지 실행된다 | task-1 스파이크(responses, chat-completions 두 모드), task-6 실제 표면 PAID, final-F3 1~4(PAID, 재시작 후 승인, PAID, payment 1행) | 충족 |
| IS-2 | 단계마다 실행 가능하고 노트가 있다 | task-11 링크 검사(32개)와 깨끗한 복사본에서 README를 재현해 health UP을 확인했다. final-F1에서 노트 00~09의 다섯 섹션을 검사했다. 단계별 커밋 11개 모두 그 시점에 `./gradlew test` 통과(각 task 증거) | 충족 |
| IS-3 | 판정은 결정적이고 인젝션에 강하다 | task-2 `PolicyEvaluatorTest`, task-4 `PromptInjectionTest`, task-9 injection 3/3 미승인, task-10 `ParallelReviewTest`(검토 실패에도 PAID) | 충족 |
| IS-4 | 신원은 위조할 수 없고 승인은 팀장만 한다 | task-4 `CallerIdentityTest`, task-5 `ApprovalAuthorizationTest`, task-8 `AssistantToolsAuthorizationTest`, final-F3 7번(404), final-F1의 `@Tool` 인자 검사 | 충족 |
| IS-5 | 재시작 뒤에도 승인 대기가 이어지고 추출을 다시 하지 않는다 | task-5 `ApprovalFlowTest`와 재시작 시나리오, task-10 `resumeDoesNotRerunTheParallelReview`, final-F3 3~4번 | 충족 |
| IS-6 | 지급은 정확히 한 번 일어난다 | task-5 `ApprovalConcurrencyTest`, task-6 `PaymentIdempotencyTest`(크래시 주입)와 `FakeErpClientTest`. final-F2에서 재신청 시 이중 지급 경로를 막고 테스트를 추가했다. | 충족(아래 한계 참고) |
| IS-7 | 기본 테스트는 결정적이고 품질은 수치로 잰다 | task-1 llm 태그 분리, task-9 기준선 보고서와 `1.010` 게이트 실패 경로, task-10 eval 비교 | 충족 |
| IS-8 | 감사, 메트릭, 마스킹, SSE가 있다 | task-7 `PiiMaskingTest`, `AuditTrailTest`, `ClaimMetricsTest`, `ClaimStreamApiTest`. task-8 `AssistantSessionTest`(세션 테이블 마스킹). final-F3 5·8·9번. final-F2에서 팀장 코멘트 마스킹과 실패 호출 감사를 보강했다. | 충족 |
| IS-9 | 도우미가 맥락을 유지하고 사용자 간 격리된다 | task-8 `AssistantSessionTest`와 실제 모델 대화(확인 후 취소, carol 격리), final-F3 6번 | 충족 |
| IS-10 | GraphAgent로 재구성해도 계약이 유지되고 장애가 격리된다 | task-10: 기존 테스트 무수정 통과, `ParallelReviewTest`, `RequiredBranchesPolicyTest`, `LeastPrivilegeTest`, eval 비교 표 | 충족 |

## 미검증 항목과 알려진 한계

1. **병렬 검토 30초 타임아웃의 실제 발동**: `RequiredBranchesPolicy.select(branches, true)`의 판단은 단위 테스트로 확인했다. 라이브러리가 실제로 30초가 지난 뒤 `timedOut=true`로 호출하는지는 확인하지 않았다. sleep 금지 원칙에 따라 계획대로 미검증으로 남긴다.
2. **DECIDING 복구 경로**: resume 도중 프로세스가 죽으면 건이 DECIDING에 남는다. 이를 복구하는 API나 스케줄러는 없고, 이 경로를 실행해 보지도 않았다. resume이 예외로 실패하는 경우는 이제 FAILED로 종결된다(final-F2).
3. **FAILED 건 재시도 API 없음**: 노트 04 과제로 남겼다.
4. **SSE 중 결제 이후 연결 끊김**: 지급 완료 건이 FAILED로 바뀌지는 않는다(`markFailed`는 RECEIVED만 바꿈). 다만 상태가 RECEIVED로 남을 수 있다(final-F2).
5. **첫 `reviewNotes: null`의 원인**: stage 10 실제 표면에서 한 번 관찰했고 재현되지 않았다. 지금은 선택 갈래가 빠지면 WARN 로그를 남긴다.
6. **eval 반복 실행(`-Deval.repeat=3`)**: 시간 때문에 돌리지 않았다.
7. **같은 세션 동시 요청 409**: 매핑 코드만 있고 결정적 테스트로는 재현하지 않았다.

## 결론

IS-1~IS-10 모두 증거 파일에 관찰이 기록돼 있다. 위 7개 항목은 검증하지 않은 것으로 명시하며, 검증된 것처럼 다루지 않는다.
