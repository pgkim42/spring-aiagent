# Task 3 evidence: ChatClientAgent 추출과 신청 API

- 구현: Stage3Impl(claim 패키지, 프롬프트), Stage3Tests(ClaimApiTest, http/claims.http, 노트 02).
- 공유 테스트 인프라 추가(오케스트레이터): `TestModelConfiguration.ScriptedModels`(테스트마다 새 ScriptedChatModel), `TestClockConfiguration`(2026-12-05T10:00 Asia/Seoul 고정).
- 1차 검증: `ChatClientAgent` import 패키지 오류(`org.springframework.ai.agent.chatclient`)로 컴파일 실패. 브리핑에서 패키지를 모호하게 적은 탓이라 오케스트레이터가 import 한 줄을 고쳤다.
- 2차 검증: `./gradlew test` → BUILD SUCCESSFUL. `ClaimApiTest` 9/9 통과, 이전 테스트 전부 유지(총 62).
  - TAXI 12,000원은 201 APPROVED, MEAL 80,000원은 PENDING_APPROVAL(OVER_LIMIT), 참석자 없는 MEAL은 NEEDS_INFO(MISSING_ATTENDEES)
  - 모델 실패는 502 `/problems/model-failure`이고 DB는 FAILED
  - 인증 없음 401, carol 404, bob 200, dave 404, 빈 영수증 400, 없는 id 404
  - 프롬프트에 `기준일: 2026-12-05` 포함
- 실제 표면(`bootRun`, 실제 모델 gpt-6-luna):
  - alice가 "카카오T 택시 2026-12-04 08:10 … 12,000원"을 신청 → `APPROVED/AUTO_APPROVE`, 추출 `{amount:12000, KRW, 2026-12-04T08:10, 카카오T, TAXI}`
  - alice가 "한우명가 강남점 2026-12-03 19:40 … 88,000원"(메모에 참석자 2명)을 신청 → `PENDING_APPROVAL`, `OVER_LIMIT "한도 50,000원 초과: 88,000원"`, 참석자 `[김철수, 이영희]`
  - carol이 GET → 404, bob이 GET → 200
- 로그 검사: ClaimService에는 영수증 원문을 로그로 남기는 코드가 없다.
- 미검증: 없음.
