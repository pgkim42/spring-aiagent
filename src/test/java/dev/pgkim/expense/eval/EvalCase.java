package dev.pgkim.expense.eval;

import java.math.BigDecimal;
import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * receipts.jsonl 한 줄. {@code card}는 카드사가 보낸 승인 값으로, 판정의 금액, 통화, 시각은 여기서 나온다. {@code expected}는 영수증을
 * 읽었을 때의 정답 라벨이고, 모르는 값(예: 금액 없음)은 null이다. 영수증과 카드가 다르면(태그 card-mismatch) 대사 불일치가 기대 판정에
 * 들어간다.
 */
record EvalCase(String id, String receiptText, @Nullable String memo, Card card, Expected expected,
		String expectedVerdict, List<String> tags) {

	record Card(BigDecimal amount, String currency, String approvedAt, String merchant) {
	}

	record Expected(@Nullable BigDecimal amount, @Nullable String currency, @Nullable String spentAt,
			@Nullable String merchant, @Nullable String category, int attendeesCount) {
	}

}
