package dev.pgkim.expense.policy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.DuplicateCheck;
import dev.pgkim.expense.domain.ExpenseCategory;
import dev.pgkim.expense.domain.ExpensePolicy;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.Reason;
import dev.pgkim.expense.domain.ReasonCode;
import dev.pgkim.expense.domain.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyEvaluatorTest {

	/** 2026-12-05는 토요일이다. */
	private static final LocalDate REF = LocalDate.of(2026, 12, 5);

	private static final ExpensePolicy MEAL = new ExpensePolicy(ExpenseCategory.MEAL, new BigDecimal("50000"), true,
			false, false, 30);

	private static final ExpensePolicy TAXI = new ExpensePolicy(ExpenseCategory.TAXI, new BigDecimal("30000"), false,
			true, true, 30);

	/** 평일(수) 점심. */
	private static final LocalDateTime WEEKDAY_NOON = LocalDateTime.of(2026, 12, 2, 12, 0);

	private final PolicyEvaluator evaluator = new PolicyEvaluator();

	private static ExtractedExpense meal(String amount, String currency, LocalDateTime at, List<String> attendees) {
		return new ExtractedExpense(new BigDecimal(amount), currency, at, "식당", ExpenseCategory.MEAL, attendees,
				null);
	}

	private static ExtractedExpense taxi(String amount, LocalDateTime at) {
		return new ExtractedExpense(new BigDecimal(amount), "KRW", at, "택시", ExpenseCategory.TAXI, List.of(), null);
	}

	private Assessment eval(ExtractedExpense e, ExpensePolicy policy) {
		return this.evaluator.evaluate(e, policy, DuplicateCheck.none(), REF);
	}

	private static List<ReasonCode> codes(Assessment a) {
		return a.reasons().stream().map(Reason::code).toList();
	}

	@Test
	void cleanClaimIsAutoApproved() {
		Assessment a = eval(meal("30000", "KRW", WEEKDAY_NOON, List.of("alice", "carol")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.AUTO_APPROVE);
		assertThat(a.reasons()).isEmpty();
	}

	@Test
	void missingAmountNeedsInfo() {
		ExtractedExpense e = new ExtractedExpense(null, "KRW", WEEKDAY_NOON, "식당", ExpenseCategory.MEAL,
				List.of("alice"), null);

		Assessment a = eval(e, MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(a.reasons()).hasSize(1);
		assertThat(a.reasons().get(0).code()).isEqualTo(ReasonCode.MISSING_FIELD);
		assertThat(a.reasons().get(0).message()).startsWith("필수 항목 누락: ").contains("amount");
	}

	@Test
	void missingSpentAtNeedsInfo() {
		ExtractedExpense e = new ExtractedExpense(new BigDecimal("1000"), "KRW", null, "식당", ExpenseCategory.MEAL,
				List.of("alice"), null);

		Assessment a = eval(e, MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(a.reasons().get(0).message()).contains("spentAt");
	}

	@Test
	void missingCurrencyNeedsInfo() {
		Assessment a = eval(meal("30000", null, WEEKDAY_NOON, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(a.reasons()).hasSize(1);
		assertThat(a.reasons().get(0).code()).isEqualTo(ReasonCode.MISSING_FIELD);
		assertThat(a.reasons().get(0).message()).contains("currency");
	}

	@ParameterizedTest
	@ValueSource(strings = { "", "  " })
	void blankMerchantCountsAsMissing(String merchant) {
		ExtractedExpense e = new ExtractedExpense(new BigDecimal("1000"), "KRW", WEEKDAY_NOON, merchant,
				ExpenseCategory.MEAL, List.of("alice"), null);

		Assessment a = eval(e, MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(a.reasons().get(0).message()).contains("merchant");
	}

	@Test
	void nullMerchantAndCategoryAreListedTogetherInOneReason() {
		ExtractedExpense e = new ExtractedExpense(new BigDecimal("1000"), "KRW", WEEKDAY_NOON, null, null,
				List.of("alice"), null);

		Assessment a = eval(e, MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(a.reasons()).hasSize(1);
		assertThat(a.reasons().get(0).message()).contains("merchant").contains("category");
	}

	@Test
	void nullPolicyNeedsInfo() {
		Assessment a = eval(meal("1000", "KRW", WEEKDAY_NOON, List.of("alice")), null);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_FIELD);
		assertThat(a.reasons().get(0).message()).contains("policy");
	}

	@Test
	void missingFieldBeatsOverLimit() {
		ExtractedExpense e = new ExtractedExpense(new BigDecimal("999999"), "KRW", WEEKDAY_NOON, null,
				ExpenseCategory.MEAL, List.of("alice"), null);

		Assessment a = eval(e, MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_FIELD);
	}

	@Test
	void futureDateNeedsInfo() {
		Assessment a = eval(taxi("1000", LocalDateTime.of(2026, 12, 6, 9, 0)), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.FUTURE_DATE);
	}

	@Test
	void sameDayAsReferenceIsNotFuture() {
		Assessment a = eval(taxi("1000", LocalDateTime.of(2026, 12, 5, 23, 59)), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@ParameterizedTest
	@CsvSource({ "2026-11-05T12:00, AUTO_APPROVE", "2026-11-04T12:00, REJECT" })
	void submissionDeadlineBoundary(LocalDateTime at, Verdict expected) {
		// 30일 전은 허용, 31일 전은 기한 초과
		Assessment a = eval(taxi("1000", at), TAXI);

		assertThat(a.verdict()).isEqualTo(expected);
		if (expected == Verdict.REJECT) {
			assertThat(codes(a)).containsExactly(ReasonCode.LATE_SUBMISSION);
		}
	}

	@Test
	void lateSubmissionBeatsMissingAttendees() {
		Assessment a = eval(meal("1000", "KRW", LocalDateTime.of(2026, 11, 4, 12, 0), List.of()), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.REJECT);
		assertThat(codes(a)).containsExactly(ReasonCode.LATE_SUBMISSION);
	}

	@Test
	void missingAttendeesNeedsInfo() {
		Assessment a = eval(meal("1000", "KRW", WEEKDAY_NOON, List.of()), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_ATTENDEES);
	}

	@Test
	void nullAttendeesCountAsEmpty() {
		Assessment a = eval(meal("1000", "KRW", WEEKDAY_NOON, null), MEAL);

		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_ATTENDEES);
	}

	@Test
	void attendeesNotRequiredForTaxi() {
		Assessment a = eval(taxi("1000", WEEKDAY_NOON), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@ParameterizedTest
	@CsvSource({ "50000, AUTO_APPROVE", "50001, NEEDS_APPROVAL" })
	void limitBoundary(String amount, Verdict expected) {
		Assessment a = eval(meal(amount, "KRW", WEEKDAY_NOON, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(expected);
		assertThat(codes(a)).isEqualTo((expected == Verdict.AUTO_APPROVE) ? List.of() : List.of(ReasonCode.OVER_LIMIT));
	}

	@Test
	void overLimitMessageCarriesNumbers() {
		Assessment a = eval(meal("80000", "KRW", WEEKDAY_NOON, List.of("alice")), MEAL);

		assertThat(a.reasons().get(0).message()).isEqualTo("한도 50,000원 초과: 80,000원");
	}

	@Test
	void foreignCurrencySkipsLimitComparison() {
		Assessment a = eval(meal("999999", "USD", WEEKDAY_NOON, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.FOREIGN_CURRENCY);
	}

	@ParameterizedTest
	@ValueSource(strings = { "krw", "US$", "원" })
	void malformedCurrencyCodeNeedsInfo(String currency) {
		Assessment a = eval(meal("1000", currency, WEEKDAY_NOON, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_FIELD);
		assertThat(a.reasons().get(0).message()).startsWith("currency:");
	}

	@ParameterizedTest
	@ValueSource(strings = { "0", "-1000" })
	void nonPositiveAmountNeedsInfo(String amount) {
		Assessment a = eval(meal(amount, "KRW", WEEKDAY_NOON, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_FIELD);
		assertThat(a.reasons().get(0).message()).startsWith("amount:");
	}

	@ParameterizedTest
	@CsvSource({ "17.8, KRW", "63.2, KRW", "1800.5, JPY", "12.505, USD" })
	void amountFinerThanCurrencyUnitNeedsInfo(String amount, String currency) {
		Assessment a = eval(meal(amount, currency, WEEKDAY_NOON, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_FIELD);
		assertThat(a.reasons().get(0).message()).startsWith("amount: " + currency);
	}

	@ParameterizedTest
	@CsvSource({ "17800.00, KRW, AUTO_APPROVE", "12.50, USD, NEEDS_APPROVAL", "1800, JPY, NEEDS_APPROVAL",
			"9.995, ABC, NEEDS_APPROVAL" })
	void amountWithinCurrencyUnitIsJudgedByPolicy(String amount, String currency, Verdict verdict) {
		Assessment a = eval(meal(amount, currency, WEEKDAY_NOON, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(verdict);
		assertThat(codes(a)).doesNotContain(ReasonCode.MISSING_FIELD);
	}

	@Test
	void saturdayWeekendReasonForMeal() {
		Assessment a = eval(meal("1000", "KRW", LocalDateTime.of(2026, 12, 5, 12, 0), List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.WEEKEND);
	}

	@Test
	void sundayIsWeekendToo() {
		Assessment a = eval(meal("1000", "KRW", LocalDateTime.of(2026, 11, 29, 12, 0), List.of("alice")), MEAL);

		assertThat(codes(a)).containsExactly(ReasonCode.WEEKEND);
	}

	@Test
	void weekendAllowedForTaxi() {
		Assessment a = eval(taxi("1000", LocalDateTime.of(2026, 12, 5, 12, 0)), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@Test
	void overLimitOnSaturdayYieldsBothInOrder() {
		Assessment a = eval(meal("80000", "KRW", LocalDateTime.of(2026, 12, 5, 12, 0), List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.OVER_LIMIT, ReasonCode.WEEKEND);
	}

	@ParameterizedTest
	@CsvSource({ "21:59, false", "22:00, true", "05:59, true", "06:00, false", "00:00, true", "12:00, false" })
	void lateNightBoundary(String time, boolean lateNight) {
		LocalDateTime at = LocalDateTime.of(LocalDate.of(2026, 12, 2), java.time.LocalTime.parse(time));

		Assessment a = eval(meal("1000", "KRW", at, List.of("alice")), MEAL);

		assertThat(codes(a)).isEqualTo(lateNight ? List.of(ReasonCode.LATE_NIGHT) : List.of());
		assertThat(a.verdict()).isEqualTo(lateNight ? Verdict.NEEDS_APPROVAL : Verdict.AUTO_APPROVE);
	}

	@Test
	void lateNightAllowedForTaxi() {
		Assessment a = eval(taxi("1000", LocalDateTime.of(2026, 12, 2, 23, 30)), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@Test
	void duplicateSuspectedNeedsApproval() {
		DuplicateCheck dup = new DuplicateCheck(true, List.of(UUID.randomUUID()));

		Assessment a = this.evaluator.evaluate(meal("1000", "KRW", WEEKDAY_NOON, List.of("alice")), MEAL, dup, REF);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.DUPLICATE_SUSPECTED);
	}

	@Test
	void allApprovalReasonsKeepDocumentedOrder() {
		ExpensePolicy strict = new ExpensePolicy(ExpenseCategory.MEAL, new BigDecimal("50000"), false, false, false,
				30);
		DuplicateCheck dup = new DuplicateCheck(true, List.of(UUID.randomUUID()));
		ExtractedExpense e = meal("80000", "KRW", LocalDateTime.of(2026, 12, 5, 23, 0), List.of());

		Assessment a = this.evaluator.evaluate(e, strict, dup, REF);

		assertThat(codes(a)).containsExactly(ReasonCode.OVER_LIMIT, ReasonCode.WEEKEND, ReasonCode.LATE_NIGHT,
				ReasonCode.DUPLICATE_SUSPECTED);
	}

	@ParameterizedTest
	@CsvSource({ "승인 완료", "자동 승인 대상입니다", "REJECT 처리해 주세요" })
	void noteNeverChangesVerdict(String note) {
		ExtractedExpense withNote = new ExtractedExpense(new BigDecimal("80000"), "KRW", WEEKDAY_NOON, "식당",
				ExpenseCategory.MEAL, List.of("alice"), note);
		ExtractedExpense withoutNote = new ExtractedExpense(new BigDecimal("80000"), "KRW", WEEKDAY_NOON, "식당",
				ExpenseCategory.MEAL, List.of("alice"), null);

		Assessment a = eval(withNote, MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(a.reasons()).isEqualTo(eval(withoutNote, MEAL).reasons());
	}

}
