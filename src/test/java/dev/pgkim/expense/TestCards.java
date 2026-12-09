package dev.pgkim.expense;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ExtractedExpense;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 테스트 준비용 카드 승인 건. 카드사 입구(API)를 거치지 않고 저장소에 바로 넣는다. 입구 자체는 {@code CardFeedApiTest}가 다룬다.
 */
public final class TestCards {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/** 영수증에서 값을 읽지 못한 스크립트 응답에 대신 쓰는 카드 값. 기준일(2026-12-05 금) 전날 평일 낮이다. */
	private static final BigDecimal DEFAULT_AMOUNT = new BigDecimal("10000");

	private static final LocalDateTime DEFAULT_APPROVED_AT = LocalDateTime.of(2026, 12, 4, 12, 0);

	private TestCards() {
	}

	public static CardTransaction issue(JdbcClient jdbc, String employeeId, BigDecimal amount, String currency,
			LocalDateTime approvedAt, String merchant) {
		CardTransaction card = new CardTransaction(UUID.randomUUID(), "TEST-" + UUID.randomUUID(), employeeId, amount,
				currency, approvedAt, merchant);
		jdbc.sql("""
				insert into card_transaction (id, approval_no, employee_id, amount, currency, approved_at, merchant_name)
				values (?, ?, ?, ?, ?, ?, ?)
				""")
			.params(card.id(), card.approvalNo(), employeeId, amount, currency, approvedAt, merchant)
			.update();
		return card;
	}

	/**
	 * 스크립트 모델이 영수증에서 읽을 값(추출 JSON)과 같은 카드 승인 건. 대사 불일치 없이 규정만 보는 보통 신청을 만든다. 추출 JSON에
	 * 없는 금액, 통화, 시각, 가맹점은 기본값을 쓴다.
	 */
	public static CardTransaction matching(JdbcClient jdbc, String employeeId, String extractionJson) {
		ExtractedExpense e = JSON.readValue(extractionJson, ExtractedExpense.class);
		return issue(jdbc, employeeId, (e.amount() != null) ? e.amount() : DEFAULT_AMOUNT,
				(e.currency() != null) ? e.currency() : "KRW",
				(e.spentAt() != null) ? e.spentAt() : DEFAULT_APPROVED_AT,
				(e.merchant() != null) ? e.merchant() : "테스트가맹점-" + UUID.randomUUID());
	}

	/** 값이 중요하지 않은 테스트(모델 실패 등)용 기본 카드 승인 건. */
	public static CardTransaction issue(JdbcClient jdbc, String employeeId) {
		return issue(jdbc, employeeId, DEFAULT_AMOUNT, "KRW", DEFAULT_APPROVED_AT, "테스트가맹점-" + UUID.randomUUID());
	}

	/**
	 * 저장소에 바로 넣을 청구 입력. 기본 값의 카드 승인 건을 새로 만들어 붙인다. 기준일은 고정 시계와 같은 2026-12-05다.
	 */
	public static ClaimRequest claimRequest(JdbcClient jdbc, String employeeId, String receiptText) {
		return new ClaimRequest(UUID.randomUUID(), issue(jdbc, employeeId), receiptText, null,
				LocalDate.of(2026, 12, 5));
	}

	/** {@code POST /api/claims} 요청 본문. */
	public static String claimBody(CardTransaction card, String receiptText, @Nullable String memo) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("cardTransactionId", card.id());
		body.put("receiptText", receiptText);
		body.put("memo", memo);
		return JSON.writeValueAsString(body);
	}

	public static String claimBody(CardTransaction card, String receiptText) {
		return claimBody(card, receiptText, null);
	}

}
