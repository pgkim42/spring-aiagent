package dev.pgkim.expense.eval;

import java.time.LocalDateTime;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.claim.ClaimInput;
import dev.pgkim.expense.claim.ClaimService;
import dev.pgkim.expense.claim.ClaimView;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.ExtractedExpense;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.agent.RunException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 평가 하네스 공용 실행기. 케이스마다 새 카드 승인 건을 만들어 alice 이름으로 청구를 제출하고 상태, 지연, 토큰 사용량을 모은다.
 * 신청은 각자 다른 카드 승인 건을 가리키므로 반복 실행해도 서로 부딪히지 않는다.
 */
final class EvalSubmitter {

	private final ClaimService claimService;

	private final JdbcClient jdbc;

	EvalSubmitter(ClaimService claimService, JdbcClient jdbc) {
		this.claimService = claimService;
		this.jdbc = jdbc;
	}

	/** 카드사가 {@code card}를 보낸 것처럼 승인 건을 만들고 그 승인 건으로 신청한다. 승인 건은 신청마다 새로 만든다. */
	Submission submit(EvalCase.Card card, String receiptText, @Nullable String memo) {
		CardTransaction issued = TestCards.issue(this.jdbc, "alice", card.amount(), card.currency(),
				LocalDateTime.parse(card.approvedAt()), card.merchant());
		ClaimView view = null;
		String status;
		String failure = null;
		long started = System.nanoTime();
		try {
			view = this.claimService.submit("alice", new ClaimInput(issued.id(), receiptText, memo));
			status = view.status().name();
		}
		catch (RunException ex) {
			status = ClaimStatus.FAILED.name();
			failure = rootCause(ex);
		}
		long latencyMs = (System.nanoTime() - started) / 1_000_000;

		long promptTokens = 0;
		long completionTokens = 0;
		if (view != null) {
			long[] tokens = this.jdbc.sql("""
					select coalesce(sum(prompt_tokens), 0), coalesce(sum(completion_tokens), 0)
					from agent_audit_event where run_id = ?
					""")
				.param(view.id().toString())
				.query((rs, i) -> new long[] { rs.getLong(1), rs.getLong(2) })
				.single();
			promptTokens = tokens[0];
			completionTokens = tokens[1];
		}
		return new Submission(view, status, failure, latencyMs, promptTokens, completionTokens);
	}

	/** 가장 안쪽 원인의 예외 종류와 메시지. 실패 케이스를 보고서에서 설명할 수 있게 남긴다. */
	private static String rootCause(Throwable ex) {
		Throwable root = ex;
		while (root.getCause() != null && root.getCause() != root) {
			root = root.getCause();
		}
		return root.getClass().getSimpleName() + ": " + root.getMessage();
	}

	/** 제출 한 건의 결과. 모델 호출이 실패하면 view는 null, status는 FAILED이고 failure에 가장 안쪽 원인이 있다. */
	record Submission(@Nullable ClaimView view, String status, @Nullable String failure, long latencyMs,
			long promptTokens, long completionTokens) {

		@Nullable ExtractedExpense extracted() {
			return (this.view != null) ? this.view.extracted() : null;
		}

	}

}
