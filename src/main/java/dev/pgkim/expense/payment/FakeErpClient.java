package dev.pgkim.expense.payment;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 멱등성 키를 지원하는 외부 ERP를 흉내 내는 클라이언트. 정확히 한 번 접수되는 것은 애플리케이션의 사전 조회가 아니라
 * {@code idempotency_key} 유니크 제약이 보장한다.
 */
@Component
public class FakeErpClient {

	private final JdbcClient jdbc;

	public FakeErpClient(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public PaymentReceipt requestPayment(PaymentCommand c) {
		Long inserted = jdbc.sql("""
				insert into payment_request (idempotency_key, claim_id, employee_id, amount, currency)
				values (:key, :claimId, :employeeId, :amount, :currency)
				on conflict (idempotency_key) do nothing
				returning id
				""")
			.param("key", c.idempotencyKey())
			.param("claimId", c.claimId())
			.param("employeeId", c.employeeId())
			.param("amount", c.amount())
			.param("currency", c.currency())
			.query(Long.class)
			.optional()
			.orElse(null);
		if (inserted != null) {
			return new PaymentReceipt("PAY-" + inserted, false);
		}
		Long existing = jdbc.sql("select id from payment_request where idempotency_key = :key")
			.param("key", c.idempotencyKey())
			.query(Long.class)
			.single();
		return new PaymentReceipt("PAY-" + existing, true);
	}

}
