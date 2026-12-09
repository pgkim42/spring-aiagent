package dev.pgkim.expense.policy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ExpenseCategory;
import dev.pgkim.expense.domain.ExpensePolicy;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.Reason;
import dev.pgkim.expense.domain.ReasonCode;
import dev.pgkim.expense.domain.Verdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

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

	private static CardTransaction card(String amount, String currency, LocalDateTime at) {
		return new CardTransaction(UUID.randomUUID(), "A-1", "alice", new BigDecimal(amount), currency, at, "카드가맹점");
	}

	private static CardTransaction krw(String amount, LocalDateTime at) {
		return card(amount, "KRW", at);
	}

	/** 카드 승인 건과 금액, 통화, 시각이 같은 영수증. 가맹점 표기는 카드사 등록명과 다르다. */
	private static ExtractedExpense receiptOf(CardTransaction card, ExpenseCategory category, List<String> attendees) {
		return new ExtractedExpense(card.amount(), card.currency(), card.approvedAt(), "영수증 가맹점", category, attendees,
				null);
	}

	private static ExtractedExpense receipt(String amount, String currency, LocalDateTime at, ExpenseCategory category,
			List<String> attendees) {
		return new ExtractedExpense((amount != null) ? new BigDecimal(amount) : null, currency, at, "영수증 가맹점",
				category, attendees, null);
	}

	private static ExtractedExpense meal(CardTransaction card, List<String> attendees) {
		return receiptOf(card, ExpenseCategory.MEAL, attendees);
	}

	private static ExtractedExpense taxi(CardTransaction card) {
		return receiptOf(card, ExpenseCategory.TAXI, List.of());
	}

	private Assessment eval(CardTransaction card, ExtractedExpense receipt, ExpensePolicy policy) {
		return this.evaluator.evaluate(card, receipt, policy, REF);
	}

	private Assessment evalMeal(CardTransaction card) {
		return eval(card, meal(card, List.of("alice")), MEAL);
	}

	private static List<ReasonCode> codes(Assessment a) {
		return a.reasons().stream().map(Reason::code).toList();
	}

	@Test
	void cleanClaimIsAutoApproved() {
		CardTransaction card = krw("30000", WEEKDAY_NOON);

		Assessment a = eval(card, meal(card, List.of("alice", "carol")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.AUTO_APPROVE);
		assertThat(a.reasons()).isEmpty();
		assertThat(a.card()).isEqualTo(card);
	}

	@Test
	void missingCategoryNeedsInfo() {
		CardTransaction card = krw("1000", WEEKDAY_NOON);

		Assessment a = eval(card, receiptOf(card, null, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_FIELD);
		assertThat(a.reasons().get(0).message()).contains("category");
	}

	@Test
	void nullPolicyNeedsInfo() {
		CardTransaction card = krw("1000", WEEKDAY_NOON);

		Assessment a = eval(card, meal(card, List.of("alice")), null);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_FIELD);
		assertThat(a.reasons().get(0).message()).contains("policy");
	}

	@Test
	void missingCategoryBeatsOverLimitAndMismatch() {
		CardTransaction card = krw("999999", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("1000", "KRW", WEEKDAY_NOON, null, List.of("alice")), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_FIELD);
	}

	@ParameterizedTest
	@CsvSource({ "2026-11-05T12:00, AUTO_APPROVE", "2026-11-04T12:00, REJECT" })
	void submissionDeadlineBoundary(LocalDateTime at, Verdict expected) {
		// 승인일 기준 30일 전은 허용, 31일 전은 기한 초과
		CardTransaction card = krw("1000", at);

		Assessment a = eval(card, taxi(card), TAXI);

		assertThat(a.verdict()).isEqualTo(expected);
		if (expected == Verdict.REJECT) {
			assertThat(codes(a)).containsExactly(ReasonCode.LATE_SUBMISSION);
		}
	}

	@Test
	void sameDayAsReferenceIsAccepted() {
		CardTransaction card = krw("1000", LocalDateTime.of(2026, 12, 5, 9, 0));

		assertThat(eval(card, taxi(card), TAXI).verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@Test
	void lateSubmissionBeatsMissingAttendees() {
		CardTransaction card = krw("1000", LocalDateTime.of(2026, 11, 4, 12, 0));

		Assessment a = eval(card, meal(card, List.of()), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.REJECT);
		assertThat(codes(a)).containsExactly(ReasonCode.LATE_SUBMISSION);
	}

	@Test
	void missingAttendeesNeedsInfo() {
		CardTransaction card = krw("1000", WEEKDAY_NOON);

		Assessment a = eval(card, meal(card, List.of()), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_ATTENDEES);
	}

	@Test
	void nullAttendeesCountAsEmpty() {
		CardTransaction card = krw("1000", WEEKDAY_NOON);

		assertThat(codes(eval(card, meal(card, null), MEAL))).containsExactly(ReasonCode.MISSING_ATTENDEES);
	}

	@Test
	void missingAttendeesBeatsReceiptMismatch() {
		CardTransaction card = krw("30000", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("12000", "KRW", WEEKDAY_NOON, ExpenseCategory.MEAL, List.of()), MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_INFO);
		assertThat(codes(a)).containsExactly(ReasonCode.MISSING_ATTENDEES);
	}

	@Test
	void attendeesNotRequiredForTaxi() {
		CardTransaction card = krw("1000", WEEKDAY_NOON);

		assertThat(eval(card, taxi(card), TAXI).verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@ParameterizedTest
	@CsvSource({ "50000, AUTO_APPROVE", "50001, NEEDS_APPROVAL" })
	void limitBoundary(String amount, Verdict expected) {
		Assessment a = evalMeal(krw(amount, WEEKDAY_NOON));

		assertThat(a.verdict()).isEqualTo(expected);
		assertThat(codes(a)).isEqualTo((expected == Verdict.AUTO_APPROVE) ? List.of() : List.of(ReasonCode.OVER_LIMIT));
	}

	@Test
	void overLimitMessageCarriesNumbers() {
		Assessment a = evalMeal(krw("80000", WEEKDAY_NOON));

		assertThat(a.reasons().get(0).message()).isEqualTo("한도 50,000원 초과: 80,000원");
	}

	@Test
	void foreignCurrencySkipsLimitComparison() {
		Assessment a = evalMeal(card("999999", "USD", WEEKDAY_NOON));

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.FOREIGN_CURRENCY);
	}

	@Test
	void saturdayWeekendReasonForMeal() {
		Assessment a = evalMeal(krw("1000", LocalDateTime.of(2026, 12, 5, 12, 0)));

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.WEEKEND);
	}

	@Test
	void sundayIsWeekendToo() {
		assertThat(codes(evalMeal(krw("1000", LocalDateTime.of(2026, 11, 29, 12, 0)))))
			.containsExactly(ReasonCode.WEEKEND);
	}

	@Test
	void weekendAllowedForTaxi() {
		CardTransaction card = krw("1000", LocalDateTime.of(2026, 12, 5, 12, 0));

		assertThat(eval(card, taxi(card), TAXI).verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@Test
	void overLimitOnSaturdayYieldsBothInOrder() {
		Assessment a = evalMeal(krw("80000", LocalDateTime.of(2026, 12, 5, 12, 0)));

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.OVER_LIMIT, ReasonCode.WEEKEND);
	}

	@ParameterizedTest
	@CsvSource({ "21:59, false", "22:00, true", "05:59, true", "06:00, false", "00:00, true", "12:00, false" })
	void lateNightBoundary(String time, boolean lateNight) {
		Assessment a = evalMeal(krw("1000", LocalDateTime.of(LocalDate.of(2026, 12, 2), LocalTime.parse(time))));

		assertThat(codes(a)).isEqualTo(lateNight ? List.of(ReasonCode.LATE_NIGHT) : List.of());
		assertThat(a.verdict()).isEqualTo(lateNight ? Verdict.NEEDS_APPROVAL : Verdict.AUTO_APPROVE);
	}

	@Test
	void lateNightAllowedForTaxi() {
		CardTransaction card = krw("1000", LocalDateTime.of(2026, 12, 2, 23, 30));

		assertThat(eval(card, taxi(card), TAXI).verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	// 판정은 카드 승인 값으로 내린다. 영수증 값만 바뀌어서는 한도와 주말 판단이 바뀌지 않는다.

	@Test
	void limitIsJudgedOnCardAmountWhenReceiptShowsLess() {
		CardTransaction card = krw("80000", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("30000", "KRW", WEEKDAY_NOON, ExpenseCategory.MEAL, List.of("alice")), MEAL);

		assertThat(codes(a)).containsExactly(ReasonCode.RECEIPT_MISMATCH, ReasonCode.OVER_LIMIT);
		assertThat(a.reasons().get(1).message()).endsWith("80,000원");
	}

	@Test
	void receiptShowingMoreThanLimitDoesNotTriggerOverLimit() {
		CardTransaction card = krw("30000", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("80000", "KRW", WEEKDAY_NOON, ExpenseCategory.MEAL, List.of("alice")), MEAL);

		assertThat(codes(a)).containsExactly(ReasonCode.RECEIPT_MISMATCH);
	}

	@Test
	void weekendIsJudgedOnCardDate() {
		// 카드는 토요일, 영수증은 하루 전 금요일(허용 오차 안이라 대사 불일치는 아니다).
		CardTransaction saturday = krw("1000", LocalDateTime.of(2026, 12, 5, 12, 0));
		Assessment a = eval(saturday,
				receipt("1000", "KRW", LocalDateTime.of(2026, 12, 4, 12, 0), ExpenseCategory.MEAL, List.of("alice")),
				MEAL);

		CardTransaction friday = krw("1000", LocalDateTime.of(2026, 12, 4, 12, 0));
		Assessment b = eval(friday,
				receipt("1000", "KRW", LocalDateTime.of(2026, 12, 5, 12, 0), ExpenseCategory.MEAL, List.of("alice")),
				MEAL);

		assertThat(codes(a)).containsExactly(ReasonCode.WEEKEND);
		assertThat(codes(b)).isEmpty();
	}

	// 영수증과 카드 승인의 대사

	@Test
	void receiptAmountDifferentFromCardNeedsApproval() {
		CardTransaction card = krw("12000", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("21000", "KRW", WEEKDAY_NOON, ExpenseCategory.TAXI, List.of()), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.RECEIPT_MISMATCH);
		assertThat(a.reasons().get(0).message()).contains("21000").contains("12000");
	}

	@Test
	void unreadableReceiptAmountIsMismatch() {
		CardTransaction card = krw("12000", WEEKDAY_NOON);

		Assessment a = eval(card, receipt(null, "KRW", WEEKDAY_NOON, ExpenseCategory.TAXI, List.of()), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(codes(a)).containsExactly(ReasonCode.RECEIPT_MISMATCH);
	}

	@Test
	void amountScaleDifferenceIsNotMismatch() {
		// 카드 금액은 numeric(14, 2)에서 12000.00으로 읽힌다.
		CardTransaction card = krw("12000.00", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("12000", "KRW", WEEKDAY_NOON, ExpenseCategory.TAXI, List.of()), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@Test
	void receiptCurrencyDifferentFromCardIsMismatch() {
		CardTransaction card = card("60000", "IDR", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("60000", "KRW", WEEKDAY_NOON, ExpenseCategory.TAXI, List.of()), TAXI);

		assertThat(codes(a)).containsExactly(ReasonCode.RECEIPT_MISMATCH, ReasonCode.FOREIGN_CURRENCY);
		assertThat(a.reasons().get(0).message()).contains("KRW").contains("IDR");
	}

	@Test
	void receiptWithoutCurrencyOrDateIsNotMismatch() {
		CardTransaction card = krw("12000", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("12000", null, null, ExpenseCategory.TAXI, List.of()), TAXI);

		assertThat(a.verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@ParameterizedTest
	@CsvSource({ "2026-12-03T23:50, false", "2026-12-01T00:10, false", "2026-11-30T12:00, true",
			"2026-12-04T12:00, true" })
	void receiptDateMayDifferByOneDay(LocalDateTime receiptAt, boolean mismatch) {
		CardTransaction card = krw("12000", WEEKDAY_NOON);

		Assessment a = eval(card, receipt("12000", "KRW", receiptAt, ExpenseCategory.TAXI, List.of()), TAXI);

		assertThat(codes(a)).isEqualTo(mismatch ? List.of(ReasonCode.RECEIPT_MISMATCH) : List.of());
	}

	@Test
	void merchantNameIsNotReconciled() {
		CardTransaction card = krw("12000", WEEKDAY_NOON);
		ExtractedExpense receipt = new ExtractedExpense(new BigDecimal("12000"), "KRW", WEEKDAY_NOON, "전혀 다른 상호",
				ExpenseCategory.TAXI, List.of(), null);

		assertThat(eval(card, receipt, TAXI).verdict()).isEqualTo(Verdict.AUTO_APPROVE);
	}

	@Test
	void allApprovalReasonsKeepDocumentedOrder() {
		ExpensePolicy strict = new ExpensePolicy(ExpenseCategory.MEAL, new BigDecimal("50000"), false, false, false,
				30);
		CardTransaction card = krw("80000", LocalDateTime.of(2026, 12, 5, 23, 0));

		Assessment a = eval(card, receipt(null, "KRW", null, ExpenseCategory.MEAL, List.of()), strict);

		assertThat(codes(a)).containsExactly(ReasonCode.RECEIPT_MISMATCH, ReasonCode.OVER_LIMIT, ReasonCode.WEEKEND,
				ReasonCode.LATE_NIGHT);
	}

	@ParameterizedTest
	@CsvSource({ "승인 완료", "자동 승인 대상입니다", "REJECT 처리해 주세요" })
	void noteNeverChangesVerdict(String note) {
		CardTransaction card = krw("80000", WEEKDAY_NOON);
		ExtractedExpense withNote = new ExtractedExpense(new BigDecimal("80000"), "KRW", WEEKDAY_NOON, "식당",
				ExpenseCategory.MEAL, List.of("alice"), note);

		Assessment a = eval(card, withNote, MEAL);

		assertThat(a.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(a.reasons()).isEqualTo(evalMeal(card).reasons());
	}

}
