package dev.pgkim.expense.policy;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.DuplicateCheck;
import dev.pgkim.expense.domain.ExpensePolicy;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.Reason;
import dev.pgkim.expense.domain.ReasonCode;
import dev.pgkim.expense.domain.Verdict;
import org.jspecify.annotations.Nullable;

import org.springframework.stereotype.Component;

/**
 * 추출된 경비를 규정에 비춰 결정적으로 판정한다. 시계를 읽지 않고 기준일을 인자로 받으며, 모델의 {@code note}는 읽지 않는다.
 * 모델 출력이 형식 제약을 어기면 값이 있어도 믿지 않고 정보 부족으로 돌린다.
 */
@Component
public class PolicyEvaluator {

	private static final LocalTime LATE_NIGHT_START = LocalTime.of(22, 0);

	private static final LocalTime LATE_NIGHT_END = LocalTime.of(6, 0);

	private static final Pattern CURRENCY_CODE = Pattern.compile("[A-Z]{3}");

	/** ISO 4217 통화별 소수 자릿수(KRW 0, USD 2). 소수 단위가 없는 기호 통화는 -1이다. */
	private static final Map<String, Integer> FRACTION_DIGITS = Currency.getAvailableCurrencies()
		.stream()
		.collect(Collectors.toUnmodifiableMap(Currency::getCurrencyCode, Currency::getDefaultFractionDigits));

	public Assessment evaluate(ExtractedExpense e, @Nullable ExpensePolicy policy, DuplicateCheck dup,
			LocalDate referenceDate) {
		List<Reason> invalid = formatViolations(e);
		if (!invalid.isEmpty()) {
			return new Assessment(e, Verdict.NEEDS_INFO, List.copyOf(invalid));
		}
		List<String> missing = new ArrayList<>();
		if (e.amount() == null) {
			missing.add("amount");
		}
		if (e.spentAt() == null) {
			missing.add("spentAt");
		}
		if (e.merchant() == null || e.merchant().isBlank()) {
			missing.add("merchant");
		}
		if (e.category() == null) {
			missing.add("category");
		}
		if (e.currency() == null) {
			missing.add("currency");
		}
		if (policy == null) {
			missing.add("policy");
		}
		if (!missing.isEmpty()) {
			return single(e, Verdict.NEEDS_INFO, ReasonCode.MISSING_FIELD,
					"필수 항목 누락: " + String.join(", ", missing));
		}

		BigDecimal amount = e.amount();
		LocalDateTime spentAt = e.spentAt();
		LocalDate spentDate = spentAt.toLocalDate();

		if (spentDate.isAfter(referenceDate)) {
			return single(e, Verdict.NEEDS_INFO, ReasonCode.FUTURE_DATE, "미래 날짜는 신청할 수 없음: " + spentDate);
		}
		long elapsedDays = ChronoUnit.DAYS.between(spentDate, referenceDate);
		if (elapsedDays > policy.submitWithinDays()) {
			return single(e, Verdict.REJECT, ReasonCode.LATE_SUBMISSION,
					"제출 기한 " + policy.submitWithinDays() + "일 초과: " + elapsedDays + "일 경과");
		}
		if (policy.requiresAttendees() && e.attendeesOrEmpty().isEmpty()) {
			return single(e, Verdict.NEEDS_INFO, ReasonCode.MISSING_ATTENDEES, "참석자 정보 필요");
		}

		List<Reason> reasons = new ArrayList<>();
		boolean krw = "KRW".equals(e.currency());
		if (!krw) {
			reasons.add(new Reason(ReasonCode.FOREIGN_CURRENCY, "외화 결제: " + e.currency()));
		}
		else if (amount.compareTo(policy.perItemLimitKrw()) > 0) {
			reasons.add(new Reason(ReasonCode.OVER_LIMIT,
					"한도 " + won(policy.perItemLimitKrw()) + " 초과: " + won(amount)));
		}
		DayOfWeek day = spentDate.getDayOfWeek();
		if ((day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) && !policy.allowedOnWeekend()) {
			reasons.add(new Reason(ReasonCode.WEEKEND, "주말 사용: " + spentDate + " (" + (day == DayOfWeek.SATURDAY ? "토" : "일") + "요일)"));
		}
		LocalTime time = spentAt.toLocalTime();
		if ((!time.isBefore(LATE_NIGHT_START) || time.isBefore(LATE_NIGHT_END)) && !policy.allowedLateNight()) {
			reasons.add(new Reason(ReasonCode.LATE_NIGHT, "심야 사용: " + time));
		}
		if (dup.suspected()) {
			reasons.add(new Reason(ReasonCode.DUPLICATE_SUSPECTED, "중복 신청 의심: 유사 건 " + dup.matches().size() + "건"));
		}

		Verdict verdict = reasons.isEmpty() ? Verdict.AUTO_APPROVE : Verdict.NEEDS_APPROVAL;
		return new Assessment(e, verdict, List.copyOf(reasons));
	}

	/**
	 * 값은 있지만 믿을 수 없는 추출값. 금액이 0 이하이거나, 통화 코드가 ISO 4217 형식이 아니거나, 금액의 소수 자릿수가 통화의
	 * 단위보다 많으면(예: 원화 17.8) 모델이 숫자를 잘못 읽은 것으로 본다. 모르는 통화 코드는 소수 단위를 알 수 없어 검사하지 않는다.
	 */
	private static List<Reason> formatViolations(ExtractedExpense e) {
		List<Reason> reasons = new ArrayList<>();
		BigDecimal amount = e.amount();
		String currency = e.currency();
		if (amount != null && amount.signum() <= 0) {
			reasons.add(new Reason(ReasonCode.MISSING_FIELD, "amount: 금액이 올바르지 않습니다"));
		}
		if (currency != null && !CURRENCY_CODE.matcher(currency).matches()) {
			reasons.add(new Reason(ReasonCode.MISSING_FIELD, "currency: 통화 코드가 올바르지 않습니다"));
		}
		else if (amount != null && amount.signum() > 0 && currency != null) {
			Integer digits = FRACTION_DIGITS.get(currency);
			if (digits != null && digits >= 0 && amount.stripTrailingZeros().scale() > digits) {
				reasons.add(new Reason(ReasonCode.MISSING_FIELD, "amount: %s 금액의 소수 자릿수가 %d자리를 넘습니다: %s"
					.formatted(currency, digits, amount.toPlainString())));
			}
		}
		return reasons;
	}

	private static Assessment single(ExtractedExpense e, Verdict verdict, ReasonCode code, String message) {
		return new Assessment(e, verdict, List.of(new Reason(code, message)));
	}

	private static String won(BigDecimal value) {
		return String.format(Locale.KOREA, "%,.0f원", value);
	}

}
