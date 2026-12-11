package dev.pgkim.expense.eval;

import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/**
 * 평가 보고서 공용 통계. 지표를 반복 회차마다 따로 구해 평균, 최소, 최대로 보여 준다. 회차 사이의 차이가 개선 폭보다 크면 그 개선은
 * 잡음과 구분되지 않는다.
 */
final class EvalStats {

	private EvalStats() {
	}

	static <T> DoubleSummaryStatistics perRepeat(List<T> results, ToIntFunction<T> repeatOf,
			ToDoubleFunction<List<T>> metric) {
		return results.stream()
			.collect(Collectors.groupingBy(repeatOf::applyAsInt))
			.values()
			.stream()
			.mapToDouble(metric)
			.summaryStatistics();
	}

	static <T> DoubleSummaryStatistics ratioPerRepeat(List<T> results, ToIntFunction<T> repeatOf, Predicate<T> ok) {
		return perRepeat(results, repeatOf, (rs) -> ratio(rs, ok));
	}

	static <T> double ratio(List<T> rs, Predicate<T> ok) {
		return rs.isEmpty() ? 0 : rs.stream().filter(ok).count() / (double) rs.size();
	}

	static <T> double avg(List<T> rs, ToLongFunction<T> f) {
		return rs.stream().mapToLong(f).average().orElse(0);
	}

	/** 표 한 줄: 이름, 평균, 최소, 최대. 비율은 소수 셋째 자리, 나머지는 정수로 쓴다. */
	static void row(StringBuilder sb, String name, DoubleSummaryStatistics s, boolean ratio) {
		String fmt = ratio ? "| %s | %.3f | %.3f | %.3f |\n" : "| %s | %.0f | %.0f | %.0f |\n";
		sb.append(fmt.formatted(name, s.getAverage(), s.getMin(), s.getMax()));
	}

}
