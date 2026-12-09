package dev.pgkim.expense.domain;

/** 판정 사유 코드. {@code expense_claim.reasons}에 이름 그대로 저장한다. */
public enum ReasonCode {

	MISSING_FIELD, LATE_SUBMISSION, MISSING_ATTENDEES, FOREIGN_CURRENCY, OVER_LIMIT, WEEKEND, LATE_NIGHT,

	/** 영수증에서 읽은 금액, 통화, 날짜가 카드 승인 건과 맞지 않는다. */
	RECEIPT_MISMATCH,

	/** V7 이전 신청의 저장된 사유를 읽으려고만 남긴다. 승인 시각이 미래인 카드 승인은 카드사 입구에서 거절한다. */
	FUTURE_DATE,

	/** V7 이전 신청의 저장된 사유를 읽으려고만 남긴다. 같은 결제의 중복 신청은 이제 카드 승인 건당 신청 하나 제약이 막는다. */
	DUPLICATE_SUSPECTED

}
