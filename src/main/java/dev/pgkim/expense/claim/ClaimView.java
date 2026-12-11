package dev.pgkim.expense.claim;

import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.agent.review.PolicyNotes;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.Reason;
import dev.pgkim.expense.domain.Verdict;
import org.jspecify.annotations.Nullable;

/**
 * 청구 조회 응답. {@code card}는 판정과 지급의 기준인 카드 승인 건이고(V7 이전 신청이면 null), {@code extracted}는 모델이
 * 영수증에서 읽은 값이다. {@code decidedBy}는 승인이나 반려를 누른 팀장이며, 멈춘 건을 누가 다시 시도할지 화면이 구분하는 데 쓴다.
 * {@code extractPromptVersion}은 {@code extracted}를 만든 추출 프롬프트 버전이다(V8 이전 추출이면 null).
 */
public record ClaimView(UUID id, ClaimStatus status, @Nullable CardTransaction card,
		@Nullable ExtractedExpense extracted, @Nullable Verdict verdict, List<Reason> reasons,
		@Nullable String approvalQuestion, @Nullable PolicyNotes reviewNotes, @Nullable String decidedBy,
		@Nullable String extractPromptVersion) {

	public static ClaimView from(ClaimRepository.ClaimRow row) {
		return new ClaimView(row.id(), row.status(), row.card(), row.extracted(), row.verdict(), row.reasons(),
				row.approvalQuestion(), row.reviewNotes(), row.decidedBy(), row.extractPromptVersion());
	}

}
