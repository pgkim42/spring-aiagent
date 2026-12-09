package dev.pgkim.expense.approval;

import java.util.UUID;

import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.ExtractedExpense;
import org.jspecify.annotations.Nullable;

/**
 * 관리자가 결정했지만 실행에 전달되는 도중 멈춘 건. 화면은 저장된 결정({@code approved})을 보여 주고, 같은 결정으로만
 * 다시 시도하게 한다.
 */
public record StuckDecisionView(UUID id, String claimantId, ClaimStatus status, @Nullable CardTransaction card,
		@Nullable ExtractedExpense extracted, boolean approved, @Nullable String comment) {

	static StuckDecisionView from(ClaimRepository.ClaimRow row) {
		// 조회 조건이 decision_approved is not null이다.
		return new StuckDecisionView(row.id(), row.employeeId(), row.status(), row.card(), row.extracted(),
				row.decisionApproved(), row.decisionComment());
	}

}
