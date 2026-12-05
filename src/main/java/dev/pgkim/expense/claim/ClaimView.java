package dev.pgkim.expense.claim;

import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.agent.review.PolicyNotes;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.Reason;
import dev.pgkim.expense.domain.Verdict;
import org.jspecify.annotations.Nullable;

/** 청구 조회 응답. */
public record ClaimView(UUID id, ClaimStatus status, @Nullable ExtractedExpense extracted, @Nullable Verdict verdict,
		List<Reason> reasons, @Nullable String approvalQuestion, @Nullable PolicyNotes reviewNotes) {

	public static ClaimView from(ClaimRepository.ClaimRow row) {
		return new ClaimView(row.id(), row.status(), row.extracted(), row.verdict(), row.reasons(),
				row.approvalQuestion(), row.reviewNotes());
	}

}
