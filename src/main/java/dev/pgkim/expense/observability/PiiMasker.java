package dev.pgkim.expense.observability;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;

/**
 * 개인정보(이메일, 카드번호, 주민등록번호, 휴대전화번호)를 가린다. 숫자 묶음 사이의 구분자는 하이픈, 공백, 점 중 하나이거나 없어도 된다.
 * 적용 순서가 중요하다. 이메일 아이디 속 숫자가 번호 패턴에 먼저 걸리지 않도록 이메일을 가장 먼저 가리고, 주민번호(13자리)가
 * 카드 패턴(13~19자리)에 먼저 걸리지 않도록 주민번호 → 휴대전화 → 카드 순으로 바꾼다. 금액, 날짜, 일반 숫자는 건드리지 않는다.
 */
public final class PiiMasker {

	/** 숫자 묶음 사이에 올 수 있는 구분자 하나. 없어도 된다. */
	private static final String SEP = "[ .-]?";

	/** 아이디만 가리고 도메인(그룹 1)은 남긴다. */
	private static final Pattern EMAIL = Pattern
		.compile("[A-Za-z0-9._%+-]+(@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*\\.[A-Za-z]{2,})");

	private static final Pattern RRN = Pattern.compile("(?<!\\d)\\d{6}" + SEP + "[1-4]\\d{6}(?!\\d)");

	private static final Pattern MOBILE = Pattern
		.compile("(?<!\\d)01[016789]" + SEP + "\\d{3,4}" + SEP + "\\d{4}(?!\\d)");

	/** 구분자로 나뉠 수 있는 13~19자리 숫자열. */
	private static final Pattern CARD = Pattern.compile("(?<!\\d)\\d(?:" + SEP + "\\d){12,18}(?!\\d)");

	private PiiMasker() {
	}

	public static @Nullable String mask(@Nullable String text) {
		if (text == null) {
			return null;
		}
		String masked = EMAIL.matcher(text).replaceAll("***$1");
		masked = RRN.matcher(masked).replaceAll("******-*******");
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
