package dev.pgkim.expense.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import tools.jackson.databind.annotation.JsonDeserialize;

import org.jspecify.annotations.Nullable;

/**
 * 모델이 영수증에서 추출한 사실. 모르는 값은 null이다. {@code note}는 모델의 관찰 메모일 뿐이고 판정에 쓰지 않는다. 모델이
 * 모르는 값을 문자열 {@code "null"}이나 빈 문자열로 답해도 null로 읽는다({@link NullTextDeserializer}).
 *
 * @param amount 결제 금액
 * @param currency ISO 4217 통화 코드(예: KRW)
 * @param spentAt 사용 일시(Asia/Seoul 현지 시각)
 * @param merchant 가맹점명
 * @param category 카테고리
 * @param attendees 참석자 이름 목록(없으면 빈 목록 또는 null)
 * @param note 모델의 관찰 메모(판정에 쓰지 않음)
 */
public record ExtractedExpense(@JsonDeserialize(using = NullTextDeserializer.class) @Nullable BigDecimal amount,
		@JsonDeserialize(using = NullTextDeserializer.class) @Nullable String currency,
		@JsonDeserialize(using = NullTextDeserializer.class) @Nullable LocalDateTime spentAt,
		@JsonDeserialize(using = NullTextDeserializer.class) @Nullable String merchant,
		@JsonDeserialize(using = NullTextDeserializer.class) @Nullable ExpenseCategory category,
		@Nullable List<String> attendees,
		@JsonDeserialize(using = NullTextDeserializer.class) @Nullable String note) {

	/** 참석자 목록을 null 없이 돌려준다. */
	public List<String> attendeesOrEmpty() {
		return (this.attendees != null) ? this.attendees : List.of();
	}

}
