package dev.pgkim.expense.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.ClaimRequest;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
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
	CardTransactionRepository cards;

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
		ClaimRequest request = TestCards.claimRequest(this.jdbc, "alice", "스타벅스 12,000원");
		UUID id = request.claimId();
		this.claims.insert("session-1", request);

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
		ClaimRequest request = TestCards.claimRequest(this.jdbc, "carol", "영수증");
		UUID id = request.claimId();
		this.claims.insert("session-2", request);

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
		ClaimRequest receivedRequest = TestCards.claimRequest(this.jdbc, "alice", "영수증");
		UUID received = receivedRequest.claimId();
		this.claims.insert("session-f1", receivedRequest);
		ClaimRequest paidRequest = TestCards.claimRequest(this.jdbc, "alice", "영수증");
		UUID paid = paidRequest.claimId();
		this.claims.insert("session-f2", paidRequest);
		this.claims.transition(paid, ClaimStatus.RECEIVED, ClaimStatus.PAID);

		assertThat(this.claims.markFailed(received)).isEqualTo(1);
		assertThat(this.claims.markFailed(paid)).isEqualTo(0);

		assertThat(this.claims.findById(received).orElseThrow().status()).isEqualTo(ClaimStatus.FAILED);
		assertThat(this.claims.findById(paid).orElseThrow().status()).isEqualTo(ClaimStatus.PAID);
	}

	@Test
	void claimRowCarriesItsCardTransaction() {
		ClaimRequest request = TestCards.claimRequest(this.jdbc, "alice", "영수증");
		this.claims.insert("session-card", request);

		CardTransaction card = this.claims.findById(request.claimId()).orElseThrow().card();

		assertThat(card).isNotNull();
		assertThat(card.id()).isEqualTo(request.card().id());
		assertThat(card.sameApprovalAs(request.card())).isTrue();
	}

	@Test
	void cardTransactionTakesOnlyOneLiveClaim() {
		ClaimRequest first = TestCards.claimRequest(this.jdbc, "alice", "첫 신청");
		this.claims.insert("session-live-1", first);
		ClaimRequest second = new ClaimRequest(UUID.randomUUID(), first.card(), "두 번째 신청", null,
				first.referenceDate());

		assertThatExceptionOfType(DuplicateKeyException.class)
			.isThrownBy(() -> this.claims.insert("session-live-2", second));
		assertThat(this.cards.findClaimable("alice")).extracting(CardTransaction::id).doesNotContain(first.card().id());
	}

	@Test
	void cardTransactionIsClaimableAgainAfterNeedsInfo() {
		ClaimRequest first = TestCards.claimRequest(this.jdbc, "alice", "참석자 빠진 신청");
		this.claims.insert("session-info-1", first);
		this.claims.transition(first.claimId(), ClaimStatus.RECEIVED, ClaimStatus.NEEDS_INFO);

		assertThat(this.cards.findClaimable("alice")).extracting(CardTransaction::id).contains(first.card().id());
		ClaimRequest again = new ClaimRequest(UUID.randomUUID(), first.card(), "참석자 넣은 신청", null,
				first.referenceDate());
		this.claims.insert("session-info-2", again);
		assertThat(this.claims.findById(again.claimId())).isPresent();
	}

}
