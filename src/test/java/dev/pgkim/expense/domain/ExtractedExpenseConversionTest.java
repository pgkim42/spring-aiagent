package dev.pgkim.expense.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.ai.converter.BeanOutputConverter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 추출 에이전트의 구조화 응답 변환. 서브에이전트는 모델 답을 {@link BeanOutputConverter}로 {@link ExtractedExpense}에
 * 바꾸므로 같은 변환기로 확인한다. 모델은 모르는 값을 JSON null 대신 문자열 "null"이나 빈 문자열로 답하기도 한다.
 */
class ExtractedExpenseConversionTest {

	private final BeanOutputConverter<ExtractedExpense> converter = new BeanOutputConverter<>(ExtractedExpense.class);

	@Test
	void nullTextMeansUnknown() {
		ExtractedExpense e = this.converter.convert("""
				{"amount":"null","currency":"","spentAt":"null","merchant":"NULL","category":" null ",
				"attendees":[],"note":"null"}
				""");

		assertThat(e.amount()).isNull();
		assertThat(e.currency()).isNull();
		assertThat(e.spentAt()).isNull();
		assertThat(e.merchant()).isNull();
		assertThat(e.category()).isNull();
		assertThat(e.note()).isNull();
	}

	@Test
	void realValuesAreKept() {
		ExtractedExpense e = this.converter.convert("""
				{"amount":12000,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"카카오T",
				"category":"TAXI","attendees":["김철수"],"note":"null 아님"}
				""");

		assertThat(e.amount()).isEqualByComparingTo(new BigDecimal("12000"));
		assertThat(e.currency()).isEqualTo("KRW");
		assertThat(e.spentAt()).isEqualTo(LocalDateTime.of(2026, 12, 4, 8, 10));
		assertThat(e.merchant()).isEqualTo("카카오T");
		assertThat(e.category()).isEqualTo(ExpenseCategory.TAXI);
		assertThat(e.attendees()).containsExactly("김철수");
		assertThat(e.note()).isEqualTo("null 아님");
	}

	@Test
	void malformedValueStillFails() {
		assertThatThrownBy(() -> this.converter.convert("""
				{"amount":12000,"currency":"KRW","spentAt":"2026-13-45T00:00:00","merchant":"카카오T",
				"category":"TAXI","attendees":[],"note":null}
				""")).isInstanceOf(RuntimeException.class);
	}

}
