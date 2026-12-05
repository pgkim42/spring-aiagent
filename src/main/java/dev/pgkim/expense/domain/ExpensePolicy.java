package dev.pgkim.expense.domain;

import java.math.BigDecimal;

/**
 * 카테고리별 경비 규정({@code expense_policy} 행).
 *
 * @param category 카테고리
 * @param perItemLimitKrw 건당 한도(원). 한도와 같은 금액은 자동 승인 대상이다.
 * @param requiresAttendees 참석자 필수 여부
 * @param allowedOnWeekend 주말 사용 허용 여부
 * @param allowedLateNight 심야(22:00 이상 또는 06:00 미만) 사용 허용 여부
 * @param submitWithinDays 사용일로부터 제출 기한(일)
 */
public record ExpensePolicy(ExpenseCategory category, BigDecimal perItemLimitKrw, boolean requiresAttendees,
		boolean allowedOnWeekend, boolean allowedLateNight, int submitWithinDays) {
}
