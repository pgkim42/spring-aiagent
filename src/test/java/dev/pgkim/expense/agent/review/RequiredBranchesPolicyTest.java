package dev.pgkim.expense.agent.review;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.ai.agent.SelectionPolicy;
import org.springframework.ai.agent.SelectionPolicy.BranchState;
import org.springframework.ai.agent.SelectionPolicy.Selection;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 가지 0 = 정책 검토(선택), 가지 1 = 중복 검사(필수). 라이브러리가 타임아웃을 벽시계로 발동시키는 부분은
 * 여기서 다루지 않는다(sleep 없이 {@code timedOut} 플래그를 직접 넘겨 정책의 판단만 본다).
 */
class RequiredBranchesPolicyTest {

	private final RequiredBranchesPolicy policy = new RequiredBranchesPolicy(1, 0);

	private static BranchState<Object> pending(String name) {
		return BranchState.pending(name);
	}

	private static BranchState<Object> ok(String name, int order) {
		return new BranchState<>(name, order, "out", null);
	}

	private static BranchState<Object> failed(String name, int order, Throwable t) {
		return new BranchState<>(name, order, null, t);
	}

	private static List<Integer> indices(Selection s) {
		assertThat(s).isInstanceOf(Selection.Selected.class);
		return ((Selection.Selected) s).indices();
	}

	@Test
	void waitsWhileBothPending() {
		assertThat(policy.select(List.of(pending("policy"), pending("duplicate")), false))
			.isInstanceOf(Selection.Waiting.class);
	}

	@Test
	void waitsForOptionalBranchWhenRequiredAlreadyDone() {
		assertThat(policy.select(List.of(pending("policy"), ok("duplicate", 0)), false))
			.isInstanceOf(Selection.Waiting.class);
	}

	@Test
	void selectsBothWhenBothSucceed() {
		assertThat(indices(policy.select(List.of(ok("policy", 1), ok("duplicate", 0)), false)))
			.containsExactlyInAnyOrder(0, 1);
	}

	@Test
	void optionalFailureStillSelectsRequired() {
		assertThat(indices(policy.select(
				List.of(failed("policy", 1, new IllegalStateException("model down")), ok("duplicate", 0)), false)))
			.containsExactly(1);
	}

	@Test
	void requiredFailureFailsTheWholeSelection() {
		var boom = new IllegalStateException("db down");
		Selection selection = policy.select(List.of(ok("policy", 0), failed("duplicate", 1, boom)), false);

		assertThat(selection).isInstanceOf(Selection.Failed.class);
		assertThat(((Selection.Failed) selection).failure()).isSameAs(boom);
	}

	@Test
	void timeoutKeepsRequiredAndDropsPendingOptional() {
		assertThat(indices(policy.select(List.of(pending("policy"), ok("duplicate", 0)), true))).containsExactly(1);
	}

	@Test
	void timeoutWithoutRequiredIsUnsatisfiable() {
		assertThat(policy.select(List.of(pending("policy"), pending("duplicate")), true))
			.isInstanceOf(Selection.Unsatisfiable.class);
	}

	@Test
	void withTimeoutExposesDuration() {
		SelectionPolicy<Object> wrapped = policy.withTimeout(Duration.ofSeconds(30));

		assertThat(wrapped.getTimeout()).isEqualTo(Duration.ofSeconds(30));
		assertThat(policy.getTimeout()).isNull();
	}

}
