# Task 11 evidence: README와 학습 노트 색인

- 작성: 오케스트레이터가 `README.md`와 `doc/learning/README.md`를 직접 썼다.
  - README: 소개 한 문단, 최종 구조 mermaid, 실행 방법, API 표, 테스트 명령, 단계별 학습 경로(노트·커밋·검증 기록 링크), "일부러 하지 않은 것" 체크리스트(OCR, 에스컬레이션, 분산 추적, requiresConfirmation, A2A, 다중 테넌트, outbox, 그리고 타임아웃 실제 발동 미검증)
  - 학습 색인: 노트 00~09 표, 권장 학습 순서, 각 노트의 변형 과제 모음
- 사실 대조: README의 엔드포인트, 권한, 메트릭 이름, 상태 값을 코드와 맞췄다.
  - 엔드포인트는 `@*Mapping`, 권한은 `SecurityConfig`, 메트릭 이름은 `ClaimMetrics`(`expense.claims.decided`, `expense.claims.agent.duration`), 상태 값은 `ClaimStatus`와 대조했다.
  - 처음 쓴 메트릭 설명("신청 결과 카운터 등")은 실제 이름으로 고쳤다.
- 링크 검사: README의 `](doc/...)` 링크 21개와 학습 색인의 상대 링크 11개가 모두 존재하는 파일을 가리킨다.
- README 절차 재현:
  - `.git`, `build`, `.gradle`을 뺀 깨끗한 복사본을 `$TMPDIR/expense-readme`에 만들고 `.env`만 넣었다.
  - `sdk env`를 실행하자 java 25.0.5.1이 선택됐다. 셸 기본값은 21이었다.
  - `set -a && . ./.env && set +a` 후 `./gradlew bootRun`을 실행했다. Compose가 새 PostgreSQL을 띄우고 Flyway V1~V5를 처음부터 적용한 뒤 기동했다(2.6초).
  - `curl localhost:8080/actuator/health` → `{"status":"UP"}`
  - README의 예시 신청(alice, 카카오T 21,600원) → PAID / AUTO_APPROVE
  - 정리: 서비스 종료, `docker compose down -v`, 복사본 삭제
- 관찰: Gradle 9.9가 `build.gradle.kts`의 `tasks.registering` 사용에 deprecation 경고(w:)를 낸다. 빌드는 성공하고 동작에는 영향이 없다. 바꾸지 않았다.
