package dev.pgkim.expense.approval;

import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.Reason;
import org.jspecify.annotations.Nullable;

/** 관리자에게 보이는 승인 대기 건. */
public record ApprovalView(UUID id, String claimantId, @Nullable String question,
		@Nullable ExtractedExpense extracted, List<Reason> reasons) {

	static ApprovalView from(ClaimRepository.ClaimRow row) {
		return new ApprovalView(row.id(), row.employeeId(), row.approvalQuestion(), row.extracted(), row.reasons());
	}

}
