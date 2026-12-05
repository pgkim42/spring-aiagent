package dev.pgkim.expense.claim;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.DuplicateCheck;
import dev.pgkim.expense.domain.EmployeeRepository;
import dev.pgkim.expense.domain.ExpensePolicy;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.PolicyRepository;
import dev.pgkim.expense.domain.Reason;
import dev.pgkim.expense.domain.ReasonCode;
import dev.pgkim.expense.domain.Verdict;
import dev.pgkim.expense.policy.PolicyEvaluator;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.RunException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.stereotype.Service;

@Service
public class ClaimService {

	private final Agent<String, ExtractedExpense> extractionAgent;

	private final ClaimRepository claims;

	private final EmployeeRepository employees;

	private final PolicyRepository policies;

	private final PolicyEvaluator evaluator;

	private final Clock clock;

	public ClaimService(Agent<String, ExtractedExpense> extractionAgent, ClaimRepository claims,
			EmployeeRepository employees, PolicyRepository policies, PolicyEvaluator evaluator, Clock clock) {
		this.extractionAgent = extractionAgent;
		this.claims = claims;
		this.employees = employees;
		this.policies = policies;
		this.evaluator = evaluator;
		this.clock = clock;
	}

	public ClaimView submit(String username, ClaimInput input) {
		UUID id = UUID.randomUUID();
		String sessionId = "claim-" + id;
		LocalDate referenceDate = LocalDate.now(this.clock);
		this.claims.insert(id, sessionId, username, input.receiptText(), input.memo(), referenceDate);

		String message = "기준일: " + referenceDate + "\n영수증:\n" + input.receiptText() + "\n메모: "
				+ (input.memo() == null ? "" : input.memo());
		ExtractedExpense extracted;
		try {
			extracted = this.extractionAgent.result(message, new RunIdentification(sessionId, id.toString())).output();
		}
		catch (RunException ex) {
			this.claims.saveOutcome(id, ClaimStatus.FAILED, null, null, List.of(), null);
			throw ex;
		}

		Assessment assessment = assess(extracted, referenceDate);
		this.claims.saveOutcome(id, statusOf(assessment.verdict()), assessment.extracted(), assessment.verdict(),
				assessment.reasons(), null);
		return ClaimView.from(this.claims.findById(id).orElseThrow());
	}

	public Optional<ClaimView> find(String username, UUID id) {
		return this.claims.findById(id).filter((row) -> isVisible(username, row)).map(ClaimView::from);
	}

	private boolean isVisible(String username, ClaimRepository.ClaimRow row) {
		if (row.employeeId().equals(username)) {
			return true;
		}
		return this.employees.findById(row.employeeId())
			.map(EmployeeRepository.Employee::managerId)
			.filter(username::equals)
			.isPresent();
	}

	private Assessment assess(ExtractedExpense extracted, LocalDate referenceDate) {
		List<Reason> violations = violations(extracted);
		if (!violations.isEmpty()) {
			return new Assessment(extracted, Verdict.NEEDS_INFO, violations);
		}
		ExpensePolicy policy = (extracted.category() == null) ? null
				: this.policies.findByCategory(extracted.category()).orElse(null);
		return this.evaluator.evaluate(extracted, policy, DuplicateCheck.none(), referenceDate);
	}

	/** 모델 출력이 형식 제약을 어기면 값이 있어도 신뢰하지 않는다. */
	private static List<Reason> violations(ExtractedExpense e) {
		List<Reason> reasons = new ArrayList<>();
		if (e.amount() != null && e.amount().compareTo(BigDecimal.ZERO) <= 0) {
			reasons.add(new Reason(ReasonCode.MISSING_FIELD, "amount: 금액이 올바르지 않습니다"));
		}
		if (e.currency() != null && !e.currency().matches("^[A-Z]{3}$")) {
			reasons.add(new Reason(ReasonCode.MISSING_FIELD, "currency: 통화 코드가 올바르지 않습니다"));
		}
		return reasons;
	}

	private static ClaimStatus statusOf(Verdict verdict) {
		return switch (verdict) {
			case AUTO_APPROVE -> ClaimStatus.APPROVED;
			case NEEDS_APPROVAL -> ClaimStatus.PENDING_APPROVAL;
			case REJECT -> ClaimStatus.REJECTED;
			case NEEDS_INFO -> ClaimStatus.NEEDS_INFO;
		};
	}

}
