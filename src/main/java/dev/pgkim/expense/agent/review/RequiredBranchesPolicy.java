package dev.pgkim.expense.agent.review;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.agent.SelectionPolicy;

/**
 * 필수 갈래 하나와 선택 갈래 하나를 가진 병렬 노드의 선택 정책.
 * 필수 갈래가 실패하면 전체가 실패하고, 선택 갈래의 실패나 시간 초과는 그 갈래만 버린다(실패 격리).
 */
public final class RequiredBranchesPolicy implements SelectionPolicy<Object> {

	private static final Logger log = LoggerFactory.getLogger(RequiredBranchesPolicy.class);

	private final int requiredIndex;

	private final int optionalIndex;

	public RequiredBranchesPolicy(int requiredIndex, int optionalIndex) {
		this.requiredIndex = requiredIndex;
		this.optionalIndex = optionalIndex;
	}

	@Override
	public Selection select(List<BranchState<Object>> branches, boolean timedOut) {
		BranchState<Object> required = branches.get(this.requiredIndex);
		BranchState<Object> optional = branches.get(this.optionalIndex);
		if (required.failed()) {
			return Selection.failed(required.failure());
		}
		if (timedOut) {
			if (!required.succeeded()) {
				return Selection.unsatisfiable("required branch '" + required.name() + "' did not finish");
			}
			return withoutOptionalUnlessSucceeded(optional);
		}
		if (required.completed() && optional.completed()) {
			return withoutOptionalUnlessSucceeded(optional);
		}
		return Selection.waiting();
	}

	private Selection withoutOptionalUnlessSucceeded(BranchState<Object> optional) {
		if (optional.succeeded()) {
			return both();
		}
		// 선택 갈래가 조용히 사라지지 않도록 제외 사유를 한 번 남긴다.
		if (optional.failed()) {
			log.warn("선택 갈래 '{}' 실패로 제외", optional.name(), optional.failure());
		}
		else {
			log.warn("선택 갈래 '{}' 시간 초과(timed out)로 제외", optional.name());
		}
		return Selection.of(this.requiredIndex);
	}

	private Selection both() {
		return Selection.of(Math.min(this.requiredIndex, this.optionalIndex),
				Math.max(this.requiredIndex, this.optionalIndex));
	}

}
