package dev.pgkim.expense.observability;

import java.time.Duration;

import dev.pgkim.expense.domain.ClaimStatus;

import io.micrometer.core.instrument.MeterRegistry;

import org.springframework.stereotype.Component;

/** 청구 처리 결과와 에이전트 소요 시간을 Micrometer 지표로 남긴다. */
@Component
public class ClaimMetrics {

	private final MeterRegistry registry;

	public ClaimMetrics(MeterRegistry registry) {
		this.registry = registry;
	}

	public void recordOutcome(ClaimStatus status) {
		this.registry.counter("expense.claims.decided", "outcome", status.name()).increment();
	}

	public void recordDuration(Duration duration) {
		this.registry.timer("expense.claims.agent.duration").record(duration);
	}

}
