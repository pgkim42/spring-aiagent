package dev.pgkim.expense.observability;

/**
 * 한 실행에서 한 단계가 쓴 토큰. 단계는 실행 경로의 첫 마디다. 추출 서브에이전트는 {@code extract}, 정책 검토 갈래는
 * {@code review[policy]}이고, 최상위 그래프는 빈 문자열이다.
 */
public record StageTokens(String stage, long promptTokens, long completionTokens) {

	/** 실행 경로({@code extract/}, {@code review[policy]/} 등)에서 단계 이름을 꺼낸다. */
	public static String stageOf(String path) {
		int slash = path.indexOf('/');
		return (slash < 0) ? path : path.substring(0, slash);
	}

	public long total() {
		return this.promptTokens + this.completionTokens;
	}

}
