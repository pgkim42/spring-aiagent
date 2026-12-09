package dev.pgkim.expense.policy;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ExpensePolicy;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.Reason;
import dev.pgkim.expense.domain.ReasonCode;
import dev.pgkim.expense.domain.Verdict;
import org.jspecify.annotations.Nullable;

import org.springframework.stereotype.Component;

/**
 * 카드 승인 건과 영수증에서 읽은 값을 규정에 비춰 결정적으로 판정한다. 시계를 읽지 않고 기준일을 인자로 받으며, 모델의
 * {@code note}는 읽지 않는다.
 *
 * <p>
 * 한도, 외화, 주말, 심야, 제출 기한은 모두 카드 승인 값으로 본다. 영수증에서는 규정에 필요한 카테고리와 참석자만 쓰고, 영수증의
 * 금액, 통화, 날짜는 카드 승인과 맞는지 대조(대사)하는 데만 쓴다. 맞지 않으면 지급 금액은 여전히 카드 승인 금액이지만 다른
 * 결제의 영수증일 수 있으므로 관리자 승인을 받는다.
 */
@Component
public class PolicyEvaluator {

	private static final LocalTime LATE_NIGHT_START = LocalTime.of(22, 0);

	private static final LocalTime LATE_NIGHT_END = LocalTime.of(6, 0);

	/**
	 * 영수증 날짜와 카드 승인일이 이만큼까지 달라도 같은 결제로 본다. 자정 무렵 결제나 매입 전표의 출력일 차이를 흡수한다. 여러 날
	 * 묵은 숙박처럼 영수증에 체크인 날짜만 적힌 경우는 대사 불일치로 나와 관리자가 본다.
	 */
	private static final long RECEIPT_DATE_TOLERANCE_DAYS = 1;

	public Assessment evaluate(CardTransaction card, ExtractedExpense receipt, @Nullable ExpensePolicy policy,
			LocalDate referenceDate) {
		if (receipt.category() == null || policy == null) {
			return single(card, receipt, Verdict.NEEDS_INFO, ReasonCode.MISSING_FIELD,
					"필수 항목 누락: " + ((receipt.category() == null) ? "category" : "policy"));
		}

		LocalDate spentDate = card.approvedAt().toLocalDate();
		long elapsedDays = ChronoUnit.DAYS.between(spentDate, referenceDate);
		if (elapsedDays > policy.submitWithinDays()) {
			return single(card, receipt, Verdict.REJECT, ReasonCode.LATE_SUBMISSION,
					"제출 기한 " + policy.submitWithinDays() + "일 초과: " + elapsedDays + "일 경과");
		}
		if (policy.requiresAttendees() && receipt.attendeesOrEmpty().isEmpty()) {
			return single(card, receipt, Verdict.NEEDS_INFO, ReasonCode.MISSING_ATTENDEES, "참석자 정보 필요");
		}

		List<Reason> reasons = new ArrayList<>(reconcile(card, receipt));
		if (!"KRW".equals(card.currency())) {
			reasons.add(new Reason(ReasonCode.FOREIGN_CURRENCY, "외화 결제: " + card.currency()));
		}
		else if (card.amount().compareTo(policy.perItemLimitKrw()) > 0) {
			reasons.add(new Reason(ReasonCode.OVER_LIMIT,
					"한도 " + won(policy.perItemLimitKrw()) + " 초과: " + won(card.amount())));
		}
		DayOfWeek day = spentDate.getDayOfWeek();
		if ((day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) && !policy.allowedOnWeekend()) {
			reasons.add(new Reason(ReasonCode.WEEKEND,
					"주말 사용: " + spentDate + " (" + (day == DayOfWeek.SATURDAY ? "토" : "일") + "요일)"));
		}
		LocalTime time = card.approvedAt().toLocalTime();
		if ((!time.isBefore(LATE_NIGHT_START) || time.isBefore(LATE_NIGHT_END)) && !policy.allowedLateNight()) {
			reasons.add(new Reason(ReasonCode.LATE_NIGHT, "심야 사용: " + time));
		}

		Verdict verdict = reasons.isEmpty() ? Verdict.AUTO_APPROVE : Verdict.NEEDS_APPROVAL;
		return new Assessment(card, receipt, verdict, List.copyOf(reasons));
	}

	/**
	 * 영수증에서 읽은 값을 카드 승인 건과 대조한다. 금액은 반드시 맞아야 하므로 읽지 못해도 불일치다. 통화와 날짜는 영수증에
	 * 적혀 있지 않은 경우가 흔해 읽었을 때만 비교한다. 가맹점명은 카드사 등록명(예: 법인명)과 영수증 표기가 달라 비교하지 않는다.
	 */
	private static List<Reason> reconcile(CardTransaction card, ExtractedExpense receipt) {
		List<Reason> reasons = new ArrayList<>();
		if (receipt.amount() == null) {
			reasons.add(mismatch("영수증에서 금액을 확인하지 못함(카드 승인 %s)".formatted(money(card.amount(), card.currency()))));
		}
		else if (receipt.amount().compareTo(card.amount()) != 0) {
			reasons.add(mismatch("영수증 금액 %s와 카드 승인 금액 %s가 다름".formatted(
					money(receipt.amount(), receipt.currency()), money(card.amount(), card.currency()))));
		}
		if (receipt.currency() != null && !receipt.currency().equals(card.currency())) {
			reasons.add(mismatch("영수증 통화 %s와 카드 승인 통화 %s가 다름".formatted(receipt.currency(), card.currency())));
		}
		if (receipt.spentAt() != null) {
			LocalDate receiptDate = receipt.spentAt().toLocalDate();
			LocalDate approvedDate = card.approvedAt().toLocalDate();
			if (Math.abs(ChronoUnit.DAYS.between(receiptDate, approvedDate)) > RECEIPT_DATE_TOLERANCE_DAYS) {
				reasons.add(mismatch("영수증 날짜 %s와 카드 승인일 %s가 %d일 넘게 다름".formatted(receiptDate, approvedDate,
						RECEIPT_DATE_TOLERANCE_DAYS)));
			}
		}
		return reasons;
	}

	private static Reason mismatch(String message) {
		return new Reason(ReasonCode.RECEIPT_MISMATCH, message);
	}

	private static Assessment single(CardTransaction card, ExtractedExpense receipt, Verdict verdict, ReasonCode code,
			String message) {
		return new Assessment(card, receipt, verdict, List.of(new Reason(code, message)));
	}

	private static String won(BigDecimal value) {
		return String.format(Locale.KOREA, "%,.0f원", value);
	}

	private static String money(BigDecimal amount, @Nullable String currency) {
		// 카드 금액은 numeric(14, 2)라 12100.00처럼 읽힌다. 영수증 값과 같은 모양으로 보이게 뒤의 0을 지운다.
		return amount.stripTrailingZeros().toPlainString() + ((currency != null) ? " " + currency : "");
	}

}
