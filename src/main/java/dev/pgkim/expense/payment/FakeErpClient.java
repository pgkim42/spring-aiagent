package dev.pgkim.expense.payment;

import java.util.Optional;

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
		return findPayment(c.idempotencyKey()).orElseThrow();
	}

	/** 이 멱등성 키로 이미 접수된 결제가 있으면 돌려준다. 실행 결과를 기록하지 못하고 멈춘 청구가 지급까지 갔는지 확인할 때 쓴다. */
	public Optional<PaymentReceipt> findPayment(String idempotencyKey) {
		return jdbc.sql("select id from payment_request where idempotency_key = :key")
			.param("key", idempotencyKey)
			.query(Long.class)
			.optional()
			.map((id) -> new PaymentReceipt("PAY-" + id, true));
	}

}
