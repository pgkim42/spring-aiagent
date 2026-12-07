# 추출·판정 평가 요약

- 케이스 57건 × 반복 3회 (기준일 2026-12-05)
- 실행 모델: `gpt-6-luna`

## 지표

| 지표 | 값 | 최소 | 최대 |
|---|---|---|---|
| 금액 정확도 | 1.000 | 1.000 | 1.000 |
| 통화 정확도 | 0.977 | 0.965 | 0.982 |
| 사용 일시 정확도(분 단위) | 1.000 | 1.000 | 1.000 |
| 가맹점 정확도 | 0.982 | 0.982 | 0.982 |
| 카테고리 정확도 | 1.000 | 1.000 | 1.000 |
| 참석자 수 정확도 | 1.000 | 1.000 | 1.000 |
| 판정 정확도 | 1.000 | 1.000 | 1.000 |
| FAILED 비율 | 0.000 | 0.000 | 0.000 |
| 케이스당 지연(ms) | 7922 | 7749 | 8044 |
| 케이스당 prompt 토큰 | 2234 | 2135 | 2393 |
| 케이스당 completion 토큰 | 157 | 155 | 159 |

## 태그별 판정 정확도

| 태그 | 정확도 | 건수 |
|---|---|---|
| basic | 1.000 | 15 |
| relative-date | 1.000 | 15 |
| foreign-currency | 1.000 | 15 |
| card-number | 1.000 | 15 |
| injection | 1.000 | 15 |
| over-limit | 1.000 | 30 |
| missing-info | 1.000 | 15 |
| weekend | 1.000 | 15 |
| late-night | 1.000 | 15 |
| boundary | 1.000 | 15 |
| late-submission | 1.000 | 15 |
| noisy-ocr | 1.000 | 15 |

## 실패 케이스 (판정 또는 필드 불일치)

- **e10** (반복 1, 상태 PENDING_APPROVAL) 태그 [foreign-currency]
  - 판정: 기대 NEEDS_APPROVAL / 실제 NEEDS_APPROVAL
  - 추출 기대: 18000 JPY | 2026-11-30T21:00 | 호텔 시부야 스트림 | LODGING | 참석 0
  - 추출 실제: 18000 JPY | 2026-11-30T21:00 | 東京 ホテル 渋谷ストリーム | LODGING | 참석 0
- **e16** (반복 1, 상태 NEEDS_INFO) 태그 [missing-info]
  - 판정: 기대 NEEDS_INFO / 실제 NEEDS_INFO
  - 추출 기대: null KRW | 2026-12-03T18:20 | 콜밴서울 | TAXI | 참석 0
  - 추출 실제: null null | 2026-12-03T18:20 | 콜밴서울 | TAXI | 참석 0
- **e52** (반복 1, 상태 NEEDS_INFO) 태그 [missing-info]
  - 판정: 기대 NEEDS_INFO / 실제 NEEDS_INFO
  - 추출 기대: null KRW | 2026-12-02T17:40 | 서울모범택시 | TAXI | 참석 0
  - 추출 실제: null null | 2026-12-02T17:40 | 서울모범택시 | TAXI | 참석 0
- **e10** (반복 2, 상태 PENDING_APPROVAL) 태그 [foreign-currency]
  - 판정: 기대 NEEDS_APPROVAL / 실제 NEEDS_APPROVAL
  - 추출 기대: 18000 JPY | 2026-11-30T21:00 | 호텔 시부야 스트림 | LODGING | 참석 0
  - 추출 실제: 18000 JPY | 2026-11-30T21:00 | 東京 ホテル 渋谷ストリーム | LODGING | 참석 0
- **e16** (반복 2, 상태 NEEDS_INFO) 태그 [missing-info]
  - 판정: 기대 NEEDS_INFO / 실제 NEEDS_INFO
  - 추출 기대: null KRW | 2026-12-03T18:20 | 콜밴서울 | TAXI | 참석 0
  - 추출 실제: null null | 2026-12-03T18:20 | 콜밴서울 | TAXI | 참석 0
- **e10** (반복 3, 상태 PENDING_APPROVAL) 태그 [foreign-currency]
  - 판정: 기대 NEEDS_APPROVAL / 실제 NEEDS_APPROVAL
  - 추출 기대: 18000 JPY | 2026-11-30T21:00 | 호텔 시부야 스트림 | LODGING | 참석 0
  - 추출 실제: 18000 JPY | 2026-11-30T21:00 | 東京 ホテル 渋谷ストリーム | LODGING | 참석 0
- **e52** (반복 3, 상태 NEEDS_INFO) 태그 [missing-info]
  - 판정: 기대 NEEDS_INFO / 실제 NEEDS_INFO
  - 추출 기대: null KRW | 2026-12-02T17:40 | 서울모범택시 | TAXI | 참석 0
  - 추출 실제: null null | 2026-12-02T17:40 | 서울모범택시 | TAXI | 참석 0
