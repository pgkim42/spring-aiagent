# Task 2 evidence: 도메인, 스키마, 인증, 판정 규칙

- 구현 분담: 도메인 타입(오케스트레이터), V1과 리포지토리(Stage2Schema), PolicyEvaluator(Stage2Policy), 보안과 노트(Stage2Security).
- 1차 검증: `./gradlew test` → 53건 중 4건 실패. `SeedDataTest`가 사용자명을 `employee.name`으로 조회해서 `EmptyResultDataAccessException`이 났다. 보정 지시 후 `employee.id`로 조회하도록 수정됐다.
- 2차 검증: `./gradlew test` → BUILD SUCCESSFUL. 결과 XML 기준:
  - `ExpenseAgentApplicationTests` 1/1
  - `RepositoryIntegrationTest` 5/5: 시드 개수, MEAL 정책, 가맹점 정규화 조회, 신청 저장/조회 왕복(jsonb), `transition` 1→0
  - `PolicyEvaluatorTest` 38/38: 규칙별, 우선순위, 경계값(한도 동일, 21:59/22:00, 05:59/06:00, 30/31일), 외화, 토요일 한도 초과 `[OVER_LIMIT, WEEKEND]`, note 무시
  - `SecurityConfigTest` 4/4: 인증 없이 `/api/claims` 401, carol의 `/api/approvals` 403, `/actuator/health` 200, bob 접근 허용
  - `SeedDataTest` 5/5: 메모리 사용자 4명과 `employee` 행의 역할·팀장 관계 일치
- `grep -rn 'now()' src/main/java`: SQL의 `updated_at = now()`(감사용 타임스탬프)만 있고 판정 로직에는 없다.
- 노트: `doc/learning/01-domain-and-rules.md`
- 미검증: 없음.
