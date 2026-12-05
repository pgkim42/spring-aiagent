package dev.pgkim.expense.domain;

/** {@code PolicyEvaluator}가 내리는 결정적 판정. LLM은 판정을 내리지 않는다. */
public enum Verdict {

	AUTO_APPROVE, NEEDS_APPROVAL, REJECT, NEEDS_INFO

}
