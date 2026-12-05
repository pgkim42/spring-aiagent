package dev.pgkim.expense.agent;

import dev.pgkim.expense.agent.review.PolicyNotes;
import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.ClaimStatus;

import org.jspecify.annotations.Nullable;

public record ClaimDecision(ClaimStatus status, Assessment assessment, @Nullable String approvalQuestion,
		@Nullable String paymentId, @Nullable PolicyNotes reviewNotes) {

}
