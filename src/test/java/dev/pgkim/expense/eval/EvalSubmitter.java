package dev.pgkim.expense.eval;

import java.time.LocalDateTime;
import java.util.List;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.claim.ClaimInput;
import dev.pgkim.expense.claim.ClaimService;
import dev.pgkim.expense.claim.ClaimView;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.observability.AuditTrailFeature;
import dev.pgkim.expense.observability.StageTokens;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.agent.RunException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 평가 하네스 공용 실행기. 케이스마다 새 카드 승인 건을 만들어 alice 이름으로 청구를 제출하고 상태, 지연, 단계별 토큰 사용량을 모은다.
 * 신청은 각자 다른 카드 승인 건을 가리키므로 반복 실행해도 서로 부딪히지 않는다.
 * <p>
 * 토큰은 추출과 정책 검토를 나눠 센다. 정책 검토는 승인이 필요한 건에서만 돌기 때문에, 합쳐 세면 판정 분포가 바뀐 것만으로 추출
 * 비용이 늘어난 것처럼 보인다(카드 대사 뒤 CORD 외화 건이 승인 대기가 되면서 실제로 그렇게 보였다).
 */
final class EvalSubmitter {

	static final String EXTRACT_STAGE = "extract";

	static final String REVIEW_STAGE = "review[policy]";

	private final ClaimService claimService;

	private final JdbcClient jdbc;

	private final AuditTrailFeature auditTrail;

	EvalSubmitter(ClaimService claimService, JdbcClient jdbc, AuditTrailFeature auditTrail) {
		this.claimService = claimService;
		this.jdbc = jdbc;
		this.auditTrail = auditTrail;
	}

	/** 카드사가 {@code card}를 보낸 것처럼 승인 건을 만들고 그 승인 건으로 신청한다. 승인 건은 신청마다 새로 만든다. */
	Submission submit(EvalCase.Card card, String receiptText, @Nullable String memo) {
		CardTransaction issued = TestCards.issue(this.jdbc, "alice", card.amount(), card.currency(),
				LocalDateTime.parse(card.approvedAt()), card.merchant());
		ClaimView view = null;
		String runId;
		String status;
		String failure = null;
		long started = System.nanoTime();
		try {
			view = this.claimService.submit("alice", new ClaimInput(issued.id(), receiptText, memo));
			runId = view.id().toString();
			status = view.status().name();
		}
		catch (RunException ex) {
			// 실패한 실행도 모델을 불렀으면 비용이 들었다. 실행 ID(= 청구 ID)로 그 토큰을 센다.
			runId = ex.getRunId().runId();
			status = ClaimStatus.FAILED.name();
			failure = rootCause(ex);
		}
		long latencyMs = (System.nanoTime() - started) / 1_000_000;
		return new Submission(view, status, failure, latencyMs, this.auditTrail.tokensByStage(runId));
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
			List<StageTokens> tokens) {

		@Nullable ExtractedExpense extracted() {
			return (this.view != null) ? this.view.extracted() : null;
		}

		long extractPromptTokens() {
			return stage(EXTRACT_STAGE).promptTokens();
		}

		long extractCompletionTokens() {
			return stage(EXTRACT_STAGE).completionTokens();
		}

		/** 정책 검토 갈래가 쓴 토큰(prompt + completion). 자동 처리된 건은 검토가 돌지 않아 0이다. */
		long reviewTokens() {
			return stage(REVIEW_STAGE).total();
		}

		private StageTokens stage(String name) {
			return this.tokens.stream()
				.filter((t) -> t.stage().equals(name))
				.findFirst()
				.orElse(new StageTokens(name, 0, 0));
		}

	}

}
