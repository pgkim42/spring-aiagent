package dev.pgkim.expense.observability;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.domain.ClaimStatus;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.chat.metadata.Usage;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** 청구 처리 결과, 에이전트 소요 시간, 모델 토큰 사용량을 Micrometer 지표로 남긴다. */
@Component
public class ClaimMetrics {

	private static final Logger log = LoggerFactory.getLogger(ClaimMetrics.class);

	private final MeterRegistry registry;

	private final long claimTokenBudget;

	public ClaimMetrics(MeterRegistry registry, @Value("${app.llm.claim-token-budget}") long claimTokenBudget) {
		this.registry = registry;
		this.claimTokenBudget = claimTokenBudget;
	}

	public void recordOutcome(ClaimStatus status) {
		this.registry.counter("expense.claims.decided", "outcome", status.name()).increment();
	}

	public void recordDuration(Duration duration) {
		this.registry.timer("expense.claims.agent.duration").record(duration);
	}

	/** 모델 호출 한 번의 토큰을 단계별로 더한다. 실패해서 다시 돌린 실행의 호출도 모두 비용이므로 빠짐없이 센다. */
	public void recordModelCall(String stage, Usage usage) {
		this.registry.counter("expense.agent.model.tokens", "stage", stage, "type", "prompt")
			.increment(usage.getPromptTokens());
		this.registry.counter("expense.agent.model.tokens", "stage", stage, "type", "completion")
			.increment(usage.getCompletionTokens());
	}

	/** 구조화 출력이 깨져 모델을 한 번 더 부른 횟수. */
	public void recordOutputRetry(String stage) {
		this.registry.counter("expense.agent.model.output.retries", "stage", stage).increment();
	}

	/**
	 * 모델 작업을 마친 청구 한 건의 누적 토큰을 남기고, 예산을 넘으면 경보 지표와 경고 로그를 남긴다. 청구마다 한 번만 부른다.
	 * 재시도 전의 실패한 실행이 쓴 토큰도 이 청구의 비용에 들어간다.
	 */
	public void recordClaimTokens(UUID claimId, List<StageTokens> stages) {
		long prompt = stages.stream().mapToLong(StageTokens::promptTokens).sum();
		long completion = stages.stream().mapToLong(StageTokens::completionTokens).sum();
		this.registry.summary("expense.claims.tokens", "type", "prompt").record(prompt);
		this.registry.summary("expense.claims.tokens", "type", "completion").record(completion);
		if (prompt + completion > this.claimTokenBudget) {
			this.registry.counter("expense.claims.token.budget.exceeded").increment();
			log.warn("claim {} used {} tokens, over the budget of {}: {}", claimId, prompt + completion,
					this.claimTokenBudget, stages);
		}
	}

}
