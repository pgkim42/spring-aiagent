package dev.pgkim.expense.domain;

/** 경비 신청의 상태. {@code expense_claim.status}에 이름 그대로 저장한다. */
public enum ClaimStatus {

	RECEIVED, NEEDS_INFO, REJECTED, PENDING_APPROVAL, DECIDING, APPROVED, PAID, CANCELLED, FAILED

}
