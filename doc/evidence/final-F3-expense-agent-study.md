# F3 evidence: 실제 모델 수동 QA

- 환경: `./gradlew bootRun`(gpt-6-luna, CLIProxyAPI Responses 모드)과 개발용 Compose PostgreSQL을 썼다. 스크립트는 `$TMPDIR/f3-part1.sh`(재시작 전)과 `$TMPDIR/f3-part2.sh`(재시작 후)다. 수정 커밋 `ee100f3` 기준 최종 실행만 판정에 썼다.
- 진행 이력:
  - 1차 시도(수정 전 코드): 가맹점 이름에 숫자를 붙인 영수증(`한식당 소담731 … 184,000원`)은 모델이 사용 일시를 null로 추출했다. 그래서 2번과 8번이 NEEDS_INFO가 됐다. 판정 로직은 정상이었고 입력이 비현실적이었던 것이므로, 실제 영수증 형식(지점명, 금액만 바꿈)으로 스크립트를 고쳤다.
  - 2차 실행(수정 전 코드 `c1ab21c`): 9개 항목이 모두 통과했다.
  - 이후 F2 리뷰에서 상태 처리 결함이 나와 코드를 고쳤고, 3차로 처음부터 다시 실행했다. 결과는 아래와 같다.

## 3차 실행 결과(코드 `ee100f3`)

| # | 시나리오 | 관찰 | 판정 |
| --- | --- | --- | --- |
| 1 | alice 평일 TAXI | `카카오T 택시 2026-12-03 08:13 … 18,953원` → `PAID / AUTO_APPROVE`. reviewNotes 요약: "택시 경비는 건당 30,000원 한도…" | 통과 |
| 2 | alice 고액 회식(참석 4명) | `한식당 소담 역삼점 … 195,300원` → `PENDING_APPROVAL / NEEDS_APPROVAL`, reasons `[OVER_LIMIT]`. reviewNotes에 요약과 우려 1건 | 통과 |
| 3 | 서버 재시작 | `o2ctl services stop` 후 프로세스가 사라졌고 health 요청은 연결 실패(000)였다. 같은 명령으로 다시 기동했고 Flyway는 "up to date"였다. | 통과 |
| 4 | 재시작 뒤 bob 승인 | `/api/approvals`에 `d6584067…`가 있었다. 승인하면 `PAID`, `payment_request`는 1행(idempotency_key = claim id), 두 번째 승인은 409 | 통과 |
| 5 | SSE 신청 | `POST /api/claims/stream` → `event:node`(accept → extract → 서브에이전트 내부 노드…), `event:tool`(lookupMerchant), `event:text` 토큰 조각이 흐르고, 마지막에 `event:result`가 `status:PAID`로 온다. 별도 캡처 기준 node 30, text 118, tool 2, result 1 | 통과 |
| 6 | 도우미 조회 후 취소 | "내 승인 대기 중인 신청 알려줘"에 3건(새 건 `8bceddf8` 포함)을 답했다. "고깃집 화로 선릉점 건 취소하고 싶어"에는 확인을 되물었고, "응, 맞아. 취소해 줘"에 취소했다. 최종 상태 `CANCELLED` | 통과 |
| 7 | carol이 alice 건 조회 | `GET /api/claims/{alice 건}` → 404 | 통과 |
| 8 | 카드번호 마스킹 | 신청 응답에 `receiptText: null`, 결과는 PAID. DB `receipt_text`는 `… 카드 ****-****-****-1111`이다. 원문이 신청 행에 0건, 감사 행 21건 중 0건 | 통과 |
| 9 | 토큰 메트릭 | `GET /actuator/metrics/gen_ai.client.token.usage`(bob) → 200, COUNT 29000 | 통과 |

## 추가 확인

- 승인 질문: 새 고액 건(한정식 다온 96,400원)의 `/api/approvals` `question`에 "정책 검토 의견(참고용): …"이 들어 있다. 4번의 jq 출력에서 `approvalQuestion`이 null로 보인 것은 승인 목록 필드 이름이 `question`이기 때문이다. 4번 대상 건 자체를 조회한 `approvalQuestion`에도 검토 의견이 있다(2차 실행 때 확인).
- 옛 데이터: 승인 목록에 `fb765fa5`, `5b7b99fe`가 남아 있었다. 두 건은 stage 3~4 개발 중(11:44, 11:49 KST)에 만들어져 체크포인트가 없고 승인 질문도 null이다. `fb765fa5`를 승인하자 F2 수정대로 FAILED로 종결됐고 지급은 0건이었다. `5b7b99fe`는 남겨 두었다. 개발 DB를 초기화하려면 `docker compose down -v`를 쓴다(노트 06).
- 정리: QA용 고액 건은 bob이 반려했고, 서비스는 종료했다.
- 미검증: 재시작 시나리오는 대기 상태에서 정상 종료하고 다시 시작한 경우만 확인했다. 실행 도중 프로세스가 죽는 경우(DECIDING 잔류)는 확인하지 않았다.
