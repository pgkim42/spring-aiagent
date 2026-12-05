package dev.pgkim.expense.approval;

import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.agent.ClaimDecision;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.agent.ManagerDecision;
import dev.pgkim.expense.claim.ClaimView;
import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimRepository.ClaimRow;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.EmployeeRepository;
import dev.pgkim.expense.observability.ClaimMetrics;
import dev.pgkim.expense.observability.PiiMasker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** 관리자 승인 흐름: 대기 목록 조회와, 중단된 에이전트 실행의 재개. */
@Service
public class ApprovalService {

	private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

	private final Agent<ClaimRequest, ClaimDecision> claimAgent;

	private final ClaimRepository claims;

	private final EmployeeRepository employees;

	private final ClaimMetrics metrics;

	public ApprovalService(Agent<ClaimRequest, ClaimDecision> claimAgent, ClaimRepository claims,
			EmployeeRepository employees, ClaimMetrics metrics) {
		this.claimAgent = claimAgent;
		this.claims = claims;
		this.employees = employees;
		this.metrics = metrics;
	}

	public List<ApprovalView> pending(String managerId) {
		return this.claims.findPendingForManager(managerId).stream().map(ApprovalView::from).toList();
	}

	public ClaimView decide(String managerId, UUID id, ApprovalInput input) {
		ClaimRow row = this.claims.findById(id)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "청구를 찾을 수 없습니다"));
		if (row.employeeId().equals(managerId)) {
			throw new ResponseStatusException(HttpStatus.FORBIDDEN, "본인의 청구는 승인할 수 없습니다");
		}
		String claimantManager = this.employees.findById(row.employeeId())
			.map(EmployeeRepository.Employee::managerId)
			.orElse(null);
		if (!managerId.equals(claimantManager)) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "청구를 찾을 수 없습니다");
		}
		// 입력 경로의 마지막 방어선: 코멘트의 개인정보는 상태·체크포인트에 닿기 전에 한 번만 가린다.
		String comment = PiiMasker.mask(input.comment());
		// 상태 선점이 동시 승인을 막는다. 두 번째 요청은 0행이라 재개 없이 409로 끝난다.
		if (this.claims.markDeciding(id, managerId, comment) == 0) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "승인 대기 상태가 아닙니다");
		}

		ClaimDecision decision;
		try {
			decision = this.claimAgent
				.resumeResult(new RunIdentification(row.sessionId(), id.toString()),
						new ManagerDecision(input.approved(), comment, managerId))
				.output();
		}
		catch (RuntimeException ex) {
			// 결정은 이미 실행에 넘겨졌고 체크포인트가 managerApproval을 지났을 수 있다.
			// PENDING_APPROVAL로 되돌리면 이후 결정이 조용히 무시될 수 있으므로 FAILED로 종결한다.
			this.claims.transition(id, ClaimStatus.DECIDING, ClaimStatus.FAILED);
			this.metrics.recordOutcome(ClaimStatus.FAILED);
			log.warn("approval resume failed, claim {} marked FAILED", id, ex);
			throw ex;
		}

		Assessment assessment = decision.assessment();
		this.claims.saveOutcome(id, decision.status(), assessment.extracted(), assessment.verdict(),
				assessment.reasons(), row.approvalQuestion());
		this.claims.saveReviewNotes(id, decision.reviewNotes());
		this.metrics.recordOutcome(decision.status());
		return ClaimView.from(this.claims.findById(id).orElseThrow());
	}

}
