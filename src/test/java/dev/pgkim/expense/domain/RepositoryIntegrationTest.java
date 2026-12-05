package dev.pgkim.expense.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
class RepositoryIntegrationTest {

	@Autowired
	EmployeeRepository employees;

	@Autowired
	PolicyRepository policies;

	@Autowired
	MerchantRepository merchants;

	@Autowired
	ClaimRepository claims;

	@Autowired
	JdbcClient jdbc;

	@Test
	void seedEmployeesAndPolicies() {
		assertThat(this.employees.findAll()).hasSize(4);
		assertThat(this.employees.findById("alice")).get()
			.satisfies((e) -> assertThat(e.managerId()).isEqualTo("bob"));
		assertThat(this.employees.findById("dave")).get().satisfies((e) -> assertThat(e.managerId()).isNull());

		for (ExpenseCategory category : ExpenseCategory.values()) {
			assertThat(this.policies.findByCategory(category)).isPresent();
		}
		ExpensePolicy meal = this.policies.findByCategory(ExpenseCategory.MEAL).orElseThrow();
		assertThat(meal.perItemLimitKrw()).isEqualByComparingTo("50000");
		assertThat(meal.requiresAttendees()).isTrue();
		assertThat(meal.allowedOnWeekend()).isFalse();
		assertThat(meal.allowedLateNight()).isFalse();
		assertThat(meal.submitWithinDays()).isEqualTo(30);
	}

	@Test
	void merchantLookupIgnoresCaseAndWhitespace() {
		MerchantRepository.Merchant merchant = this.merchants.findByName("카카오 T").orElseThrow();
		assertThat(merchant.category()).isEqualTo(ExpenseCategory.TAXI);
		assertThat(merchant.displayName()).isEqualTo("카카오T");
		assertThat(this.merchants.findByName("없는 가게")).isEmpty();
	}

	@Test
	void claimRoundTrip() {
		UUID id = UUID.randomUUID();
		this.claims.insert(id, "session-1", "alice", "스타벅스 12,000원", null, LocalDate.of(2026, 12, 5));

		ClaimRepository.ClaimRow inserted = this.claims.findById(id).orElseThrow();
		assertThat(inserted.status()).isEqualTo(ClaimStatus.RECEIVED);
		assertThat(inserted.extracted()).isNull();
		assertThat(inserted.verdict()).isNull();
		assertThat(inserted.reasons()).isEmpty();
		assertThat(this.claims.findClaimant(id)).isEqualTo("alice");

		ExtractedExpense extracted = new ExtractedExpense(new BigDecimal("12000"), "KRW",
				LocalDateTime.of(2026, 12, 4, 12, 30), "스타벅스", ExpenseCategory.MEAL, List.of("alice", "carol"),
				"점심");
		List<Reason> reasons = List.of(new Reason(ReasonCode.WEEKEND, "주말 사용"));
		this.claims.saveOutcome(id, ClaimStatus.PENDING_APPROVAL, extracted, Verdict.NEEDS_APPROVAL, reasons,
				"승인할까요?");

		ClaimRepository.ClaimRow saved = this.claims.findById(id).orElseThrow();
		assertThat(saved.status()).isEqualTo(ClaimStatus.PENDING_APPROVAL);
		assertThat(saved.verdict()).isEqualTo(Verdict.NEEDS_APPROVAL);
		assertThat(saved.reasons()).isEqualTo(reasons);
		assertThat(saved.approvalQuestion()).isEqualTo("승인할까요?");
		assertThat(saved.extracted()).isNotNull();
		assertThat(saved.extracted().amount()).isEqualByComparingTo("12000");
		assertThat(saved.extracted().currency()).isEqualTo("KRW");
		assertThat(saved.extracted().spentAt()).isEqualTo(LocalDateTime.of(2026, 12, 4, 12, 30));
		assertThat(saved.extracted().category()).isEqualTo(ExpenseCategory.MEAL);
		assertThat(saved.extracted().attendees()).containsExactly("alice", "carol");
	}

	@Test
	void transitionIsAtomic() {
		UUID id = UUID.randomUUID();
		this.claims.insert(id, "session-2", "carol", "영수증", "메모", LocalDate.of(2026, 12, 5));

		assertThat(this.claims.transition(id, ClaimStatus.RECEIVED, ClaimStatus.DECIDING)).isEqualTo(1);
		assertThat(this.claims.transition(id, ClaimStatus.RECEIVED, ClaimStatus.DECIDING)).isEqualTo(0);
		assertThat(this.claims.findById(id).orElseThrow().status()).isEqualTo(ClaimStatus.DECIDING);
	}

	@Test
	void findClaimantThrowsForMissingClaim() {
		assertThatIllegalStateException().isThrownBy(() -> this.claims.findClaimant(UUID.randomUUID()));
	}

	@Test
	void markFailedOnlyChangesReceivedClaims() {
		UUID received = UUID.randomUUID();
		this.claims.insert(received, "session-f1", "alice", "영수증", null, LocalDate.of(2026, 12, 5));
		UUID paid = UUID.randomUUID();
		this.claims.insert(paid, "session-f2", "alice", "영수증", null, LocalDate.of(2026, 12, 5));
		this.claims.transition(paid, ClaimStatus.RECEIVED, ClaimStatus.PAID);

		assertThat(this.claims.markFailed(received)).isEqualTo(1);
		assertThat(this.claims.markFailed(paid)).isEqualTo(0);

		assertThat(this.claims.findById(received).orElseThrow().status()).isEqualTo(ClaimStatus.FAILED);
		assertThat(this.claims.findById(paid).orElseThrow().status()).isEqualTo(ClaimStatus.PAID);
	}

	@Test
	void failedClaimWithPaymentStillCountsAsDuplicateCandidate() {
		String merchant = "dupfailed" + UUID.randomUUID().toString().replace("-", "");
		LocalDateTime spentAt = LocalDateTime.of(2026, 12, 4, 12, 30);
		BigDecimal amount = new BigDecimal("777123");
		UUID paidThenFailed = failedClaim(merchant, amount, spentAt);
		this.jdbc.sql("""
				insert into payment_request (idempotency_key, claim_id, employee_id, amount, currency)
				values (:key, :claimId, 'alice', :amount, 'KRW')""")
			.param("key", "key-" + paidThenFailed)
			.param("claimId", paidThenFailed)
			.param("amount", amount)
			.update();
		UUID failedWithoutPayment = failedClaim(merchant, amount, spentAt);

		List<UUID> candidates = this.claims.findDuplicateCandidates("alice", UUID.randomUUID(), amount, merchant,
				spentAt.minusHours(1), spentAt.plusHours(1));

		assertThat(candidates).containsExactly(paidThenFailed).doesNotContain(failedWithoutPayment);
	}

	private UUID failedClaim(String merchant, BigDecimal amount, LocalDateTime spentAt) {
		UUID id = UUID.randomUUID();
		this.claims.insert(id, "session-" + id, "alice", "영수증", null, LocalDate.of(2026, 12, 5));
		ExtractedExpense extracted = new ExtractedExpense(amount, "KRW", spentAt, merchant, ExpenseCategory.MEAL,
				List.of("alice"), null);
		this.claims.saveOutcome(id, ClaimStatus.FAILED, extracted, Verdict.NEEDS_APPROVAL, List.of(), null);
		return id;
	}

}
