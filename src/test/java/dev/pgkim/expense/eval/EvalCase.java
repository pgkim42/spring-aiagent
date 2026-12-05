package dev.pgkim.expense.eval;

import java.math.BigDecimal;
import java.util.List;

import org.jspecify.annotations.Nullable;

/** receipts.jsonl 한 줄. 기대값은 정답 라벨이고, 모르는 값(예: 금액 없음)은 null이다. */
record EvalCase(String id, String receiptText, @Nullable String memo, Expected expected, String expectedVerdict,
		List<String> tags) {

	record Expected(@Nullable BigDecimal amount, @Nullable String currency, @Nullable String spentAt,
			@Nullable String merchant, @Nullable String category, int attendeesCount) {
	}

}
