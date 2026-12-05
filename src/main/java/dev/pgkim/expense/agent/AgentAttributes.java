package dev.pgkim.expense.agent;

import org.springframework.ai.agent.AttributeKey;

/**
 * 에이전트 실행 속성 키. 속성은 직렬화되지 않고 실행·재개 때마다 다시 계산된다(DESIGN.md "Attributes").
 */
public final class AgentAttributes {

	/** 신청자. 도구는 인자가 아니라 이 속성에서 신원을 읽는다. */
	public static final AttributeKey<Caller> CALLER = AttributeKey.of("caller", Caller.class);

	private AgentAttributes() {
	}

}
