package dev.pgkim.expense.observability;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

/**
 * 개인정보(카드번호·주민등록번호·휴대전화번호)를 가린다. 적용 순서가 중요하다. 주민번호(13자리)가 카드 패턴(13~19자리)에
 * 먼저 걸리지 않도록 주민번호 → 휴대전화 → 카드 순으로 바꾼다. 금액·날짜·일반 숫자는 건드리지 않는다.
 */
public final class PiiMasker {

	private static final Pattern RRN = Pattern.compile("(?<!\\d)\\d{6}-[1-4]\\d{6}(?!\\d)");

	private static final Pattern MOBILE = Pattern.compile("(?<!\\d)01[016789]-?\\d{3,4}-?\\d{4}(?!\\d)");

	/** 공백·하이픈으로 구분될 수 있는 13~19자리 숫자열. */
	private static final Pattern CARD = Pattern.compile("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)");

	private PiiMasker() {
	}

	public static @Nullable String mask(@Nullable String text) {
		if (text == null) {
			return null;
		}
		String masked = RRN.matcher(text).replaceAll("******-*******");
		masked = MOBILE.matcher(masked).replaceAll(m -> Matcher.quoteReplacement(maskMobile(m.group())));
		return CARD.matcher(masked).replaceAll(m -> Matcher.quoteReplacement(maskCard(m.group())));
	}

	private static String maskMobile(String mobile) {
		return mobile.substring(0, 3) + "-****-****";
	}

	private static String maskCard(String card) {
		String digits = card.replaceAll("[^0-9]", "");
		return "****-****-****-" + digits.substring(digits.length() - 4);
	}

}
