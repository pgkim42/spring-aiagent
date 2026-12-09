package dev.pgkim.expense.payment;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.domain.ClaimRepository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class FakeErpClientTest {

	@Autowired
	FakeErpClient erp;

	@Autowired
	ClaimRepository claims;

	@Autowired
	JdbcClient jdbc;

	private UUID newClaim() {
		ClaimRequest request = TestCards.claimRequest(jdbc, "alice", "영수증");
		claims.insert("claim-" + request.claimId(), request);
		return request.claimId();
	}

	private PaymentCommand command(String key, UUID claimId) {
		return new PaymentCommand(key, claimId, "alice", new BigDecimal("12000.00"), "KRW");
	}

	private int rows(UUID claimId) {
		return jdbc.sql("select count(*) from payment_request where claim_id = ?")
			.param(claimId)
			.query(Integer.class)
			.single();
	}

	@Test
	void sameKeyTwiceCreatesOneRow() {
		UUID claimId = newClaim();
		String key = "key-" + UUID.randomUUID();

		PaymentReceipt first = erp.requestPayment(command(key, claimId));
		PaymentReceipt second = erp.requestPayment(command(key, claimId));

		assertThat(first.duplicate()).isFalse();
		assertThat(second.duplicate()).isTrue();
		assertThat(second.paymentId()).isEqualTo(first.paymentId());
		assertThat(rows(claimId)).isEqualTo(1);
	}

	@Test
	void differentKeysCreateTwoRows() {
		UUID claimId = newClaim();

		PaymentReceipt first = erp.requestPayment(command("key-" + UUID.randomUUID(), claimId));
		PaymentReceipt second = erp.requestPayment(command("key-" + UUID.randomUUID(), claimId));

		assertThat(first.duplicate()).isFalse();
		assertThat(second.duplicate()).isFalse();
		assertThat(second.paymentId()).isNotEqualTo(first.paymentId());
		assertThat(rows(claimId)).isEqualTo(2);
	}

	@Test
	void concurrentSameKeyCreatesExactlyOneRow() throws Exception {
		UUID claimId = newClaim();
		PaymentCommand command = command("key-" + UUID.randomUUID(), claimId);
		CountDownLatch start = new CountDownLatch(1);
		Callable<PaymentReceipt> call = () -> {
			start.await();
			return erp.requestPayment(command);
		};

		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Future<PaymentReceipt> a = pool.submit(call);
			Future<PaymentReceipt> b = pool.submit(call);
			start.countDown();
			List<PaymentReceipt> receipts = List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));

			assertThat(receipts).filteredOn(r -> !r.duplicate()).hasSize(1);
			assertThat(receipts.get(0).paymentId()).isEqualTo(receipts.get(1).paymentId());
			assertThat(rows(claimId)).isEqualTo(1);
		}
		finally {
			pool.shutdownNow();
		}
	}

}
