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
import dev.pgkim.expense.payment.FakeErpClient;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/** 관리자 승인 흐름: 대기 목록 조회, 중단된 에이전트 실행의 재개, 재개 도중 멈춘 건의 재시도. */
@Service
public class ApprovalService {

	private static final Logger log = LoggerFactory.getLogger(ApprovalService.class);

	private final Agent<ClaimRequest, ClaimDecision> claimAgent;

	private final ClaimRepository claims;

	private final EmployeeRepository employees;

	private final ClaimMetrics metrics;

	private final FakeErpClient erpClient;

	private final CheckpointStore checkpointStore;

	public ApprovalService(Agent<ClaimRequest, ClaimDecision> claimAgent, ClaimRepository claims,
			EmployeeRepository employees, ClaimMetrics metrics, FakeErpClient erpClient,
			CheckpointStore checkpointStore) {
		this.claimAgent = claimAgent;
		this.claims = claims;
		this.employees = employees;
		this.metrics = metrics;
		this.erpClient = erpClient;
		this.checkpointStore = checkpointStore;
	}

	public List<ApprovalView> pending(String managerId) {
		return this.claims.findPendingForManager(managerId).stream().map(ApprovalView::from).toList();
	}

	/** 내가 결정했는데 실행에 전달되는 도중 멈춘 건. 화면의 "멈춘 결정" 목록이 쓴다. */
	public List<StuckDecisionView> stuck(String managerId) {
		return this.claims.findStuckDecisions(managerId).stream().map(StuckDecisionView::from).toList();
	}

	public ClaimView decide(String managerId, UUID id, ApprovalInput input) {
		ClaimRow row = managedClaim(managerId, id);
		// 입력 경로의 마지막 방어선: 코멘트의 개인정보는 상태·체크포인트에 닿기 전에 한 번만 가린다.
		String comment = PiiMasker.mask(input.comment());
		// 상태 선점이 동시 승인을 막는다. 두 번째 요청은 0행이라 재개 없이 409로 끝난다.
		// 결정 자체도 함께 남겨 두어, 재개 도중 멈추면 같은 결정으로만 다시 이어 갈 수 있게 한다.
		if (this.claims.markDeciding(id, managerId, input.approved(), comment) == 0) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "승인 대기 상태가 아닙니다");
		}
		RunIdentification runId = new RunIdentification(row.sessionId(), id.toString());
		return resume(id, runId, new ManagerDecision(input.approved(), comment, managerId), row.approvalQuestion());
	}

	/**
	 * 내가 내린 결정이 실행에 전달되는 도중 실패했거나 멈춘 건을 같은 결정으로 다시 이어 간다. 대상은 결정이 기록된
	 * FAILED이거나 {@link ClaimRepository#STALE_AFTER}보다 오래 DECIDING에 머문 건이다. 결정을 바꿀 수는 없다.
	 * 반려한 건이 재시도로 지급되거나, 승인한 건이 두 번 지급되는 일은 없다(저장된 결정과 결제 멱등성 키).
	 */
	public ClaimView retry(String managerId, UUID id) {
		managedClaim(managerId, id);
		if (this.claims.claimDecisionForRetry(id, managerId) == 0) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "다시 시도할 수 있는 상태가 아닙니다");
		}
		// 선점한 뒤에 다시 읽는다. 선점 조건이 결정(decision_approved)이 기록돼 있음을 확인했다.
		ClaimRow row = this.claims.findById(id).orElseThrow();
		ManagerDecision decision = new ManagerDecision(row.decisionApproved(), row.decisionComment(), managerId);
		RunIdentification runId = new RunIdentification(row.sessionId(), id.toString());
		// ERP 지급 기록이 있으면 실행은 이미 지급까지 끝났다. 남은 체크포인트(V7 이전 구조라 지금 코드로 읽을 수
		// 없을 수도 있다)는 읽지 않고 지워서, 재개로 지급 노드를 다시 돌리지 않고 상태만 PAID로 맞춘다.
		if (this.erpClient.findPayment(runId.runId()).isPresent()) {
			this.checkpointStore.delete(runId);
			return finishRetry(id, ClaimStatus.PAID);
		}
		if (this.checkpointStore.getLatestSnapshot(runId) == null) {
			return settleFinishedRun(id, runId, decision);
		}
		// 체크포인트가 승인 대기(prepareApproval)에 있으면 결정을 전달하고, 결정 뒤(applyDecision 등)에 있으면
		// 그 지점부터 이어 간다. 어느 쪽이든 같은 결정을 넘긴다.
		return resume(id, runId, decision, row.approvalQuestion());
	}

	/** 404/403 판정을 포함해 이 관리자가 결정할 수 있는 청구를 돌려준다. */
	private ClaimRow managedClaim(String managerId, UUID id) {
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
		return row;
	}

	private ClaimView resume(UUID id, RunIdentification runId, ManagerDecision managerDecision,
			String approvalQuestion) {
		ClaimDecision decision;
		try {
			decision = this.claimAgent.resumeResult(runId, managerDecision).output();
		}
		catch (RuntimeException ex) {
			// 결정은 이미 실행에 넘겨졌고 체크포인트가 managerApproval을 지났을 수 있다.
			// PENDING_APPROVAL로 되돌리면 이후 결정이 조용히 무시될 수 있으므로 FAILED로 종결한다.
			// 결정은 저장돼 있으므로 같은 관리자가 retry로 같은 결정을 다시 이어 갈 수 있다.
			this.claims.transition(id, ClaimStatus.DECIDING, ClaimStatus.FAILED);
			this.metrics.recordOutcome(ClaimStatus.FAILED);
			log.warn("approval resume failed, claim {} marked FAILED", id, ex);
			throw ex;
		}

		Assessment assessment = decision.assessment();
		this.claims.saveOutcome(id, decision.status(), assessment.extracted(), assessment.verdict(),
				assessment.reasons(), approvalQuestion);
		this.claims.saveReviewNotes(id, decision.reviewNotes());
		this.metrics.recordOutcome(decision.status());
		return ClaimView.from(this.claims.findById(id).orElseThrow());
	}

	/**
	 * 체크포인트가 없다는 것은 실행이 이미 끝났다는 뜻이다(끝난 실행은 체크포인트를 지운다). 결과 기록만 빠졌으므로
	 * ERP의 지급 기록과 저장된 결정으로 상태를 맞춘다. 실행을 다시 돌리지 않는다.
	 */
	private ClaimView settleFinishedRun(UUID id, RunIdentification runId, ManagerDecision decision) {
		ClaimStatus outcome;
		if (this.erpClient.findPayment(runId.runId()).isPresent()) {
			outcome = ClaimStatus.PAID;
		}
		else if (!decision.approved()) {
			outcome = ClaimStatus.REJECTED;
		}
		else {
			// 승인했는데 지급 기록도, 이어 갈 체크포인트도 없다. 체크포인트가 생기기 전의 옛 청구 같은 경우다.
			this.claims.transition(id, ClaimStatus.DECIDING, ClaimStatus.FAILED);
			this.metrics.recordOutcome(ClaimStatus.FAILED);
			throw new ResponseStatusException(HttpStatus.CONFLICT, "이어 갈 실행 기록이 없어 다시 시도할 수 없습니다");
		}
		return finishRetry(id, outcome);
	}

	private ClaimView finishRetry(UUID id, ClaimStatus outcome) {
		this.claims.transition(id, ClaimStatus.DECIDING, outcome);
		this.metrics.recordOutcome(outcome);
		return ClaimView.from(this.claims.findById(id).orElseThrow());
	}

}
