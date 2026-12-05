package dev.pgkim.expense.claim;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.pgkim.expense.agent.ApprovalRequest;
import dev.pgkim.expense.agent.ClaimDecision;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.EmployeeRepository;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.stereotype.Service;

@Service
public class ClaimService {

	private final Agent<ClaimRequest, ClaimDecision> claimAgent;

	private final ClaimRepository claims;

	private final EmployeeRepository employees;

	private final Clock clock;

	public ClaimService(Agent<ClaimRequest, ClaimDecision> claimAgent, ClaimRepository claims,
			EmployeeRepository employees, Clock clock) {
		this.claimAgent = claimAgent;
		this.claims = claims;
		this.employees = employees;
		this.clock = clock;
	}

	public ClaimView submit(String username, ClaimInput input) {
		UUID id = UUID.randomUUID();
		String sessionId = "claim-" + id;
		LocalDate referenceDate = LocalDate.now(this.clock);
		this.claims.insert(id, sessionId, username, input.receiptText(), input.memo(), referenceDate);

		ClaimDecision decision;
		try {
			decision = this.claimAgent
				.result(new ClaimRequest(id, input.receiptText(), input.memo(), referenceDate),
						new RunIdentification(sessionId, id.toString()))
				.output();
		}
		catch (InteractionRequiredException ex) {
			// 에이전트가 관리자 승인을 기다리며 멈췄다. 상태는 체크포인트에 있고 여기서는 대기 상태만 기록한다.
			ApprovalRequest request = (ApprovalRequest) ex.getPayload();
			Assessment assessment = request.assessment();
			this.claims.saveOutcome(id, ClaimStatus.PENDING_APPROVAL, assessment.extracted(), assessment.verdict(),
					assessment.reasons(), request.question());
			return ClaimView.from(this.claims.findById(id).orElseThrow());
		}
		catch (RunException ex) {
			this.claims.saveOutcome(id, ClaimStatus.FAILED, null, null, List.of(), null);
			throw ex;
		}

		Assessment assessment = decision.assessment();
		this.claims.saveOutcome(id, decision.status(), assessment.extracted(), assessment.verdict(),
				assessment.reasons(), decision.approvalQuestion());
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

}
