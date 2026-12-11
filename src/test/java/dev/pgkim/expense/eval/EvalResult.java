package dev.pgkim.expense.eval;

import java.util.List;

/** 케이스 한 건을 한 번 실행한 결과. 필드별 일치 여부와 실제 값(보고서용 문자열)을 함께 담는다. */
record EvalResult(int repeat, String id, List<String> tags, String status, String expectedVerdict,
		String actualVerdict, boolean amountOk, boolean currencyOk, boolean spentAtOk, boolean merchantOk,
		boolean categoryOk, boolean attendeesOk, String expectedSummary, String actualSummary, long latencyMs,
		long extractPromptTokens, long extractCompletionTokens, long reviewTokens) {

	boolean verdictOk() {
		return this.expectedVerdict.equals(this.actualVerdict);
	}

}
