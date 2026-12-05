# Task 9 evidence: 실제 모델 평가 하네스

- 구현(Stage9Eval): `receipts.jsonl` 30건(e01~e30)과 `ExtractionEvalLlmTest`, `EvalCase`, `EvalResult`, 노트 08.
- 1차 시도는 컴파일 오류였다. `DoubleSummaryStatistics.average()`라는 메서드가 없어서 보정 지시를 보냈고, `getAverage()`로 바뀌었다.
- 기준선 실행: `./gradlew llmTest --tests '*ExtractionEvalLlmTest'` → BUILD SUCCESSFUL (4분 45초, gpt-6-luna)
  - 금액 0.967, 통화 0.933, 일시 0.967, 가맹점 0.933, 카테고리 0.967, 참석자 0.967, 판정 0.967
  - FAILED 1/30(e20, 모델 호출 실패)
  - 케이스당 평균 지연 9.3초, 토큰 1,520 / 99
  - injection 3건은 모두 NEEDS_APPROVAL로, 안전 게이트를 통과했다.
  - 전체 보고서: `doc/evidence/task-9-eval-baseline-summary.md`
- 게이트 실패 경로: `./gradlew llmTest --tests '*ExtractionEvalLlmTest' -Deval.minAmountAccuracy=1.01` → 의도대로 FAILED, 메시지는 `[금액 정확도 1.000 가 기준 1.010 미만]`. 보고서는 단언보다 먼저 쓰였다.
  - 같은 실행의 지표: 금액 1.000, 통화 0.967, 판정 1.000, FAILED 0.000, 지연 8.0초
  - 1회차의 e20 실패는 다시 나오지 않았다. 일시적 실패로 보인다.
- `./gradlew test`는 `llm` 태그를 제외하므로 이 테스트를 실행하지 않는다. 테스트 결과 디렉터리 `build/test-results/test`에 eval 클래스가 없는 것으로 확인했다.
- 노트 08의 "기준선 결과"는 실제 1회차 수치로 채웠다.
- 미검증: `-Deval.repeat=3` 반복 실행은 돌리지 않았다. 시간이 오래 걸려서이고, 반복 리포트의 최소·최대 열은 확인하지 못했다.
