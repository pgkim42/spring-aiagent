package dev.pgkim.expense.eval;

import dev.pgkim.expense.claim.ClaimInput;
import dev.pgkim.expense.claim.ClaimService;
import dev.pgkim.expense.claim.ClaimView;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.ExtractedExpense;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.agent.RunException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 평가 하네스 공용 실행기. alice 이름으로 청구를 제출해 상태, 지연, 토큰 사용량을 모으고, 다음 케이스에 영향을 주지 않도록 평가가
 * 남긴 청구를 정리한다.
 */
final class EvalSubmitter {

	private final ClaimService claimService;

	private final JdbcClient jdbc;

	EvalSubmitter(ClaimService claimService, JdbcClient jdbc) {
		this.claimService = claimService;
		this.jdbc = jdbc;
	}

	Submission submit(String receiptText, @Nullable String memo) {
		ClaimView view = null;
		String status;
		String failure = null;
		long started = System.nanoTime();
		try {
			view = this.claimService.submit("alice", new ClaimInput(receiptText, memo));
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
			// 반복·재실행에서 같은 가맹점·금액이 중복 의심으로 잡히지 않도록 평가가 끝난 청구를 정리한다. 운영의 중복 규칙은
			// 상태와 무관하게 payment_request가 있는 청구를 중복 후보로 보므로(이중 결제 방지) 취소만으로는 부족하다.
			// 그 규칙은 그대로 두고, 버려지는 평가용 Testcontainers DB에서만 결제 요청 행을 지운 뒤 취소 상태로 돌린다.
			this.jdbc.sql("delete from payment_request where claim_id = ?").param(view.id()).update();
			this.jdbc.sql("update expense_claim set status = 'CANCELLED' where id = ?").param(view.id()).update();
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
