package dev.pgkim.expense.claim;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import dev.pgkim.expense.agent.ApprovalRequest;
import dev.pgkim.expense.agent.ClaimAgentFactory;
import dev.pgkim.expense.agent.ClaimDecision;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.CardTransactionRepository;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.EmployeeRepository;
import dev.pgkim.expense.observability.AuditTrailFeature;
import dev.pgkim.expense.observability.ClaimMetrics;
import dev.pgkim.expense.observability.PiiMasker;
import dev.pgkim.expense.payment.FakeErpClient;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.AgentRun;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.RunException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.RunEvent;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.graph.NodeEvent;
import org.springframework.ai.agent.model.ModelEvent;
import org.springframework.ai.agent.tools.ToolEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Service
public class ClaimService {

	private static final Logger log = LoggerFactory.getLogger(ClaimService.class);

	private static final Duration STREAM_TIMEOUT = Duration.ofSeconds(120);

	/** 내 신청 목록이 보여 주는 기간. 도우미 도구(MyClaimsTools)와 같은 90일이다. */
	private static final int RECENT_DAYS = 90;

	private final Agent<ClaimRequest, ClaimDecision> claimAgent;

	private final ClaimRepository claims;

	private final EmployeeRepository employees;

	private final Clock clock;

	private final ClaimMetrics metrics;

	private final JsonMapper jsonMapper;

	private final FakeErpClient erpClient;

	private final CheckpointStore checkpointStore;

	private final CardTransactionRepository cards;

	private final AuditTrailFeature auditTrail;

	private final ClaimAgentFactory agentFactory;

	public ClaimService(Agent<ClaimRequest, ClaimDecision> claimAgent, ClaimRepository claims,
			EmployeeRepository employees, Clock clock, ClaimMetrics metrics, JsonMapper jsonMapper,
			FakeErpClient erpClient, CheckpointStore checkpointStore, CardTransactionRepository cards,
			AuditTrailFeature auditTrail, ClaimAgentFactory agentFactory) {
		this.cards = cards;
		this.auditTrail = auditTrail;
		this.agentFactory = agentFactory;
		this.claimAgent = claimAgent;
		this.claims = claims;
		this.employees = employees;
		this.clock = clock;
		this.metrics = metrics;
		this.jsonMapper = jsonMapper;
		this.erpClient = erpClient;
		this.checkpointStore = checkpointStore;
	}

	/** 실행 한 건에 필요한 입력. 영수증 원문은 저장·모델 호출 전에 여기서 마스킹한다. */
	private record Prepared(UUID id, ClaimRequest request, RunIdentification runId) {
	}

	/** 클라이언트가 끊겨 SSE 전송이 더는 불가능함을 알리는 내부 신호. */
	private static final class ClientGoneException extends RuntimeException {

		ClientGoneException(Throwable cause) {
			super(cause);
		}

	}

	/** 남의 카드 승인 건이거나 없는 건이면 404, 이미 살아 있는 신청이 붙은 승인 건이면 409다. */
	private Prepared prepare(String username, ClaimInput input) {
		CardTransaction card = this.cards.findOwned(input.cardTransactionId(), username)
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "카드 승인 내역을 찾을 수 없습니다"));
		UUID id = UUID.randomUUID();
		String sessionId = "claim-" + id;
		ClaimRequest request = new ClaimRequest(id, card, PiiMasker.mask(input.receiptText()),
				PiiMasker.mask(input.memo()), LocalDate.now(this.clock));
		try {
			this.claims.insert(sessionId, request);
		}
		catch (DuplicateKeyException ex) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 신청한 카드 승인 내역입니다");
		}
		return new Prepared(id, request, new RunIdentification(sessionId, id.toString()));
	}

	public ClaimView submit(String username, ClaimInput input) {
		Prepared prepared = prepare(username, input);
		return execute(prepared.id(), prepared.request(), prepared.runId());
	}

	/**
	 * 관리자 결정 전에 실패했거나 처리하던 프로세스가 죽어 멈춘 본인 청구를 다시 실행한다. 대상이 아니면 409다.
	 * 체크포인트가 남아 있으면 그 지점부터 이어 가고, 없으면 처음부터 실행한다. 관리자 결정이 기록된 건은
	 * 결정을 바꾸지 않도록 {@code ApprovalService.retry}로만 이어 간다.
	 */
	public ClaimView retry(String username, UUID id) {
		ClaimRepository.ClaimRow row = this.claims.findById(id)
			.filter((claim) -> claim.employeeId().equals(username))
			.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "청구를 찾을 수 없습니다"));
		if (this.claims.claimForRetry(id, username) == 0) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "다시 시도할 수 있는 상태가 아닙니다");
		}
		RunIdentification runId = new RunIdentification(row.sessionId(), id.toString());
		// 지급까지 끝났는데 결과만 기록하지 못한 건은 다시 실행하지 않는다. 처음부터 다시 추출하면 이미 지급한 건의
		// 판정이 달라질 수 있다. 지급 여부는 실행 ID(= 결제 멱등성 키)로 ERP에 묻는다.
		if (this.erpClient.findPayment(runId.runId()).isPresent()) {
			this.checkpointStore.delete(runId);
			this.claims.transition(id, ClaimStatus.RECEIVED, ClaimStatus.PAID);
			this.metrics.recordOutcome(ClaimStatus.PAID);
			return ClaimView.from(this.claims.findById(id).orElseThrow());
		}
		// 저장된 영수증은 입구에서 이미 마스킹됐다. 기준일도 처음 신청한 날을 그대로 쓴다. 카드 승인 건이 없는 V7 이전 신청 중
		// 재시도 대상(지급 기록 없는 FAILED, RECEIVED)은 V7이 모두 취소했으므로 여기까지 오는 행에는 카드 승인 건이 있다.
		CardTransaction card = Objects.requireNonNull(row.card(), "카드 승인 내역 없는 신청: " + id);
		return execute(id, new ClaimRequest(id, card, row.receiptText(), row.memo(), row.referenceDate()), runId);
	}

	/** 실행 한 번을 끝까지 돌리고 결과를 기록한다. 이미 체크포인트가 있는 실행이면 그 지점부터 이어 간다. */
	private ClaimView execute(UUID id, ClaimRequest request, RunIdentification runId) {
		long started = System.nanoTime();
		try {
			ClaimDecision decision = this.claimAgent.result(request, runId).output();
			return complete(id, decision);
		}
		catch (InteractionRequiredException ex) {
			// 에이전트가 관리자 승인을 기다리며 멈췄다. 상태는 체크포인트에 있고 여기서는 대기 상태만 기록한다.
			return pending(id, (ApprovalRequest) ex.getPayload());
		}
		catch (RunException ex) {
			failed(id);
			throw ex;
		}
		finally {
			this.metrics.recordDuration(Duration.ofNanos(System.nanoTime() - started));
		}
	}

	/**
	 * 같은 일을 SSE로 진행 상황과 함께 수행한다. 실행은 가상 스레드에서 이벤트 소스를 블로킹으로 읽는다.
	 * 클라이언트가 끊기면 실행을 취소하고 청구를 FAILED로 남긴다.
	 */
	public SseEmitter stream(String username, ClaimInput input) {
		Prepared prepared = prepare(username, input);
		SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT.toMillis());
		AtomicReference<AgentRun<ClaimDecision>> runRef = new AtomicReference<>();
		AtomicBoolean finished = new AtomicBoolean();
		Runnable cancel = () -> {
			if (!finished.get()) {
				AgentRun<ClaimDecision> run = runRef.get();
				if (run != null) {
					run.cancel();
				}
			}
		};
		emitter.onCompletion(cancel);
		emitter.onTimeout(cancel);
		emitter.onError((ex) -> cancel.run());
		Thread.ofVirtual().name("claim-stream-" + prepared.id()).start(() -> consume(prepared, emitter, runRef, finished));
		return emitter;
	}

	private void consume(Prepared prepared, SseEmitter emitter, AtomicReference<AgentRun<ClaimDecision>> runRef,
			AtomicBoolean finished) {
		UUID id = prepared.id();
		long started = System.nanoTime();
		try (AgentRun<ClaimDecision> run = this.claimAgent.run(prepared.request(), prepared.runId())) {
			runRef.set(run);
			var events = run.events();
			while (events.receiveNext()) {
				AgentEvent event = events.next();
				if (event instanceof NodeEvent.NodeStartedEvent e) {
					send(emitter, "node", Map.of("phase", "started", "path", e.path(), "node", e.node()));
				}
				else if (event instanceof NodeEvent.NodeCompletedEvent e) {
					send(emitter, "node", Map.of("phase", "completed", "path", e.path(), "node", e.node()));
				}
				else if (event instanceof ToolEvent.ToolCallStartedEvent e) {
					send(emitter, "tool", Map.of("name", e.name()));
				}
				else if (event instanceof ModelEvent.ModelFrameEvent e
						&& e.frame() instanceof ChatModelFrame.TextDelta delta) {
					send(emitter, "text", Map.of("text", delta.text()));
				}
				else if (event instanceof RunEvent.RunCompletedEvent e) {
					ClaimView view = complete(id, (ClaimDecision) e.output());
					finish(emitter, finished, "result", view);
					return;
				}
				else if (event instanceof RunEvent.RunInterruptedEvent e) {
					ClaimView view = pending(id, (ApprovalRequest) e.payload());
					finish(emitter, finished, "interrupted", view);
					return;
				}
			}
			// 터미널 이벤트 없이 끝났다 = 취소되었다.
			cancelledByClient(id);
			finished.set(true);
			emitter.complete();
		}
		catch (ClientGoneException ex) {
			cancelledByClient(id);
			finished.set(true);
		}
		catch (RunException ex) {
			failed(id);
			finishQuietly(emitter, finished, "error", Map.of("type", "/problems/model-failure"));
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			cancelledByClient(id);
			finished.set(true);
			emitter.complete();
		}
		catch (IOException ex) {
			failed(id);
			finishQuietly(emitter, finished, "error", Map.of("type", "/problems/model-failure"));
		}
		catch (RuntimeException ex) {
			log.warn("claim stream failed: {}", id, ex);
			failed(id);
			finishQuietly(emitter, finished, "error", Map.of("type", "/problems/model-failure"));
		}
		finally {
			this.metrics.recordDuration(Duration.ofNanos(System.nanoTime() - started));
		}
	}

	private void finish(SseEmitter emitter, AtomicBoolean finished, String name, Object data) {
		finished.set(true);
		send(emitter, name, data);
		emitter.complete();
	}

	private void finishQuietly(SseEmitter emitter, AtomicBoolean finished, String name, Object data) {
		finished.set(true);
		try {
			send(emitter, name, data);
			emitter.complete();
		}
		catch (ClientGoneException ex) {
			// 이미 끊긴 연결: 상태는 위에서 기록했다.
		}
	}

	private void send(SseEmitter emitter, String name, Object data) {
		try {
			emitter.send(SseEmitter.event().name(name).data(this.jsonMapper.writeValueAsString(data)));
		}
		catch (IOException | IllegalStateException ex) {
			throw new ClientGoneException(ex);
		}
	}

	/** 클라이언트가 취소해 끝난 청구를 FAILED로 남긴다. 이미 종료 상태가 된 청구는 건드리지 않는다. */
	void cancelledByClient(UUID id) {
		if (this.claims.markCancelled(id) > 0) {
			this.metrics.recordOutcome(ClaimStatus.FAILED);
		}
	}

	private ClaimView complete(UUID id, ClaimDecision decision) {
		Assessment assessment = decision.assessment();
		this.claims.saveOutcome(id, decision.status(), assessment.extracted(), assessment.verdict(),
				assessment.reasons(), null);
		this.claims.saveReviewNotes(id, decision.reviewNotes());
		this.metrics.recordOutcome(decision.status());
		recordModelWork(id);
		return ClaimView.from(this.claims.findById(id).orElseThrow());
	}

	/**
	 * 추출 결과를 만든 프롬프트 버전과 청구의 누적 토큰을 남긴다. 모델 작업은 여기(complete, pending)에서 끝나고, 재시도는
	 * 실패하거나 멈춘 청구에만 허락되므로 청구마다 한 번만 불린다. 관리자 결정 뒤 재개는 모델을 부르지 않는다.
	 */
	private void recordModelWork(UUID id) {
		this.claims.saveExtractPromptVersion(id, this.agentFactory.extractPromptVersion());
		this.metrics.recordClaimTokens(id, this.auditTrail.tokensByStage(id.toString()));
	}

	private ClaimView pending(UUID id, ApprovalRequest request) {
		Assessment assessment = request.assessment();
		this.claims.saveOutcome(id, ClaimStatus.PENDING_APPROVAL, assessment.extracted(), assessment.verdict(),
				assessment.reasons(), request.question());
		this.claims.saveReviewNotes(id, request.reviewNotes());
		this.metrics.recordOutcome(ClaimStatus.PENDING_APPROVAL);
		recordModelWork(id);
		return ClaimView.from(this.claims.findById(id).orElseThrow());
	}

	/** 접수 단계(RECEIVED)에 머문 청구만 FAILED로 바꾼다. 이미 결제·대기 등 결과가 기록된 청구는 덮어쓰지 않는다. */
	private void failed(UUID id) {
		if (this.claims.markFailed(id) > 0) {
			this.metrics.recordOutcome(ClaimStatus.FAILED);
		}
	}

	/** 최근 90일 동안 본인이 신청한 건의 요약. 도우미 도구와 같은 쿼리를 다시 쓴다. */
	public List<ClaimRepository.RecentClaim> recent(String username) {
		return this.claims.findRecent(username, LocalDate.now(this.clock).minusDays(RECENT_DAYS));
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
