# 01. 도메인 모델과 정책 규칙

## 무엇을 배웠나

- **LLM은 추출, 코드는 결정.** 모델은 영수증 문장에서 금액, 날짜, 가맹점, 참석자 같은 값을 뽑는 일만 해요(`ExtractedExpense`). 승인할지 반려할지는 모델이 아니라 순수 함수인 `PolicyEvaluator`(`dev.pgkim.expense.policy`)가 정해요. 같은 입력이면 항상 같은 결과가 나오고, 단위 테스트로 모든 경계를 고정할 수 있어요.
- **규칙 평가 순서.** `MISSING_FIELD` → `FUTURE_DATE` → `LATE_SUBMISSION` → `MISSING_ATTENDEES` → 승인 사유(`FOREIGN_CURRENCY`, `OVER_LIMIT`, `WEEKEND`, `LATE_NIGHT`, `DUPLICATE_SUSPECTED`) 순서예요.
  - 데이터가 불완전하면 뒤의 규칙은 의미가 없어서 가장 먼저 걸러요. 날짜가 없는데 주말인지 물을 수 없어요.
  - 반려 사유(미래 날짜, 기한 초과, 참석자 누락)는 사람이 승인해도 뒤집을 수 없는 하드 규칙이라 승인 사유보다 먼저 봐요. 승인 사유는 사람이 판단하면 되는 소프트 규칙이에요.
- **기준일은 제출 시점에 고정해요.** `referenceDate`는 제출 순간 주입된 `Clock`에서 한 번 뽑아 쓰고, 이후에는 다시 `now()`를 부르지 않아요. 그래야 나중에 같은 청구를 다시 평가해도 결과가 같고, 테스트도 `Clock.fixed`로 재현돼요.
- **JPA를 쓰지 않는 이유.** `JdbcClient`를 쓰면 SQL이 코드에 그대로 보여요. 어떤 쿼리가 나가는지, 상태 전이가 어떤 `UPDATE ... WHERE status = ?`로 이뤄지는지 숨겨지지 않아서 학습에 맞아요.
- **인메모리 사용자는 학습 전용이에요.** 실무에서는 사내 IdP(OIDC 등)가 인증을 맡고, 앱은 토큰만 검증해요. `{noop}pass`는 평문 비밀번호라서 절대 운영에 쓰면 안 돼요.
- **stateless Basic API에서 CSRF를 끄는 이유.** CSRF는 브라우저가 쿠키나 세션을 자동으로 붙이는 점을 노려요. 이 API는 세션을 만들지 않고 요청마다 `Authorization` 헤더로 인증해서 그 공격 면이 없어요.

시드 사용자 (`V1`의 `employee` 행과 `SecurityConfig`의 사용자가 같아야 해요):

| 사용자 | 역할 | 매니저 |
| --- | --- | --- |
| alice | EMPLOYEE | bob |
| carol | EMPLOYEE | bob |
| bob | MANAGER (+EMPLOYEE) | dave |
| dave | MANAGER (+EMPLOYEE) | 없음 |

## 코드 위치

- `src/main/java/dev/pgkim/expense/domain/`: enum, `ExtractedExpense`, `Assessment` 같은 레코드와 저장소.
- `src/main/java/dev/pgkim/expense/policy/PolicyEvaluator.java`: 순수 함수 정책 평가기.
- `src/main/java/dev/pgkim/expense/security/SecurityConfig.java`: 인메모리 사용자와 `SecurityFilterChain`.
- `src/main/resources/db/migration/V1__core_schema.sql`: 스키마와 시드 데이터.

## 실무 함정

- **규칙 순서를 바꾸면 결과가 바뀌어요.** 승인 사유를 먼저 계산하면 필수값이 빠진 청구도 "승인 필요"로 흘러갈 수 있어요. 순서를 테스트로 고정해 두세요.
- **정책 안에서 `LocalDate.now()`를 부르면** 테스트가 날짜에 따라 깨지고, 재평가 결과도 달라져요.
- **시드 불일치.** 인메모리 사용자 역할과 `employee.role`이 어긋나면 화면에서는 매니저인데 결재선에는 없는 일이 생겨요. `SeedDataTest`가 이를 확인해요.
- **`anyRequest().denyAll()`.** 매칭 규칙이 없는 경로는 기본적으로 막아요. 새 엔드포인트를 만들 때 규칙을 추가하는 걸 잊으면 403이 나요.
- **인증과 인가 응답이 달라요.** 자격 증명이 없으면 401, 있지만 권한이 없으면 403이에요.

## 직접 해볼 과제

1. `PolicyEvaluator`의 규칙 순서를 일부러 바꿔서(예: 승인 사유를 먼저) 어떤 테스트가 깨지는지 확인해 보세요.
2. `/actuator/info`를 직원도 볼 수 있게 열고, `SecurityConfigTest`에 그 동작을 검증하는 테스트를 추가해 보세요. 규칙 순서가 왜 중요한지도 같이 확인해 보세요.
3. 새 직원 `erin`(매니저 carol)을 V1 시드와 `SecurityConfig`에 추가하고 `SeedDataTest`가 통과하도록 고쳐 보세요.

## 확인 방법

```bash
./gradlew test --tests '*PolicyEvaluatorTest' --tests '*SeedDataTest' --tests '*SecurityConfigTest'
```
