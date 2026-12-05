package dev.pgkim.expense.agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.agent.tools.ClaimHistoryTools;
import dev.pgkim.expense.agent.tools.MerchantTools;
import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.domain.DuplicateCheck;
import dev.pgkim.expense.domain.ExpensePolicy;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.PolicyRepository;
import dev.pgkim.expense.domain.Reason;
import dev.pgkim.expense.domain.ReasonCode;
import dev.pgkim.expense.domain.Verdict;
import dev.pgkim.expense.policy.DuplicateDetector;
import dev.pgkim.expense.policy.PolicyEvaluator;
import dev.pgkim.expense.payment.FakeErpClient;
import dev.pgkim.expense.payment.PaymentCommand;
import dev.pgkim.expense.observability.AuditTrailFeature;
import dev.pgkim.expense.observability.PiiMaskingInterceptor;
import dev.pgkim.expense.payment.PaymentReceipt;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentListener;
import org.springframework.ai.agent.AgentInterceptor;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.graph.GraphWalker;
import org.springframework.ai.agent.graph.ModelGraphAgent;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.agent.graph.builtins.ToolCallLoop;
import org.springframework.ai.agent.serialization.SerializableStorage.Key;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.graph.Node;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/** 경비 청구 에이전트 그래프를 만든다. 체크포인트 저장소만 호출자가 고른다. */
@Component
public class ClaimAgentFactory {

	private static final Key<ClaimRequest> CLAIM_REQUEST = Key.of("claimRequest", ClaimRequest.class);

	private static final Key<Assessment> ASSESSMENT = Key.of("assessment", Assessment.class);

	/** 한 번의 실행에서 그래프가 밟을 수 있는 최대 스텝 수. 초과하면 실행이 실패한다. */
	private static final int MAX_ITERATIONS = 30;

	private final ChatModel chatModel;

	private final Resource extractPrompt;

	private final MerchantTools merchantTools;

	private final ClaimHistoryTools claimHistoryTools;

	private final ClaimRepository claimRepository;

	private final PolicyRepository policyRepository;

	private final PolicyEvaluator policyEvaluator;

	private final DuplicateDetector duplicateDetector;

	private final ObjectProvider<AgentListener<?>> listeners;

	private final FakeErpClient erpClient;

	private final PiiMaskingInterceptor piiMaskingInterceptor;

	private final AuditTrailFeature auditTrailFeature;

	public ClaimAgentFactory(ChatModel chatModel, @Value("classpath:prompts/extract-system.st") Resource extractPrompt,
			MerchantTools merchantTools, ClaimHistoryTools claimHistoryTools, ClaimRepository claimRepository,
			PolicyRepository policyRepository, PolicyEvaluator policyEvaluator, DuplicateDetector duplicateDetector,
			ObjectProvider<AgentListener<?>> listeners, FakeErpClient erpClient,
			PiiMaskingInterceptor piiMaskingInterceptor, AuditTrailFeature auditTrailFeature) {
		this.piiMaskingInterceptor = piiMaskingInterceptor;
		this.auditTrailFeature = auditTrailFeature;
		this.chatModel = chatModel;
		this.extractPrompt = extractPrompt;
		this.merchantTools = merchantTools;
		this.claimHistoryTools = claimHistoryTools;
		this.claimRepository = claimRepository;
		this.policyRepository = policyRepository;
		this.policyEvaluator = policyEvaluator;
		this.duplicateDetector = duplicateDetector;
		this.listeners = listeners;
		this.erpClient = erpClient;
	}

	public Agent<ClaimRequest, ClaimDecision> create(CheckpointStore store) {
		return create(store, List.of());
	}

	/**
	 * 체크포인트 인터셉터 안쪽에 인터셉터를 끼운다. 노드가 끝난 직후 체크포인트 저장 전에 장애를 주입하는 데 쓴다.
	 */
	public Agent<ClaimRequest, ClaimDecision> create(CheckpointStore store,
			List<AgentInterceptor<?>> innerInterceptors) {
		Node<ClaimRequest, ClaimRequest> accept = AgentNodes.builder("accept")
			.inputType(ClaimRequest.class)
			.outputType(ClaimRequest.class)
			.action((request, ctx) -> {
				ctx.getStorage().set(CLAIM_REQUEST, request);
				return request;
			})
			.build();

		Node<ClaimRequest, ExtractedExpense> extract = AgentNodes.subgraph("extract",
				ToolCallLoop.builder()
					.inputType(ClaimRequest.class, ClaimMessages::userMessage)
					.outputType(ExtractedExpense.class)
					.build());

		Node<ExtractedExpense, Assessment> evaluate = AgentNodes.builder("evaluate")
			.inputType(ExtractedExpense.class)
			.outputType(Assessment.class)
			.action((extracted, ctx) -> {
				ClaimRequest request = ctx.getStorage().get(CLAIM_REQUEST);
				Caller caller = ctx.requireAttribute(AgentAttributes.CALLER);
				Assessment assessment;
				List<Reason> violations = violations(extracted);
				if (!violations.isEmpty()) {
					assessment = new Assessment(extracted, Verdict.NEEDS_INFO, violations);
				}
				else {
					ExpensePolicy policy = (extracted.category() == null) ? null
							: this.policyRepository.findByCategory(extracted.category()).orElse(null);
					DuplicateCheck duplicate = this.duplicateDetector.check(caller.employeeId(), request.claimId(),
							extracted);
					assessment = this.policyEvaluator.evaluate(extracted, policy, duplicate, request.referenceDate());
				}
				// 재개 후 applyDecision이 판정 결과를 꺼내 쓸 수 있도록 실행 저장소에 남긴다.
				ctx.getStorage().set(ASSESSMENT, assessment);
				return assessment;
			})
			.build();

		Node<Assessment, ClaimDecision> finish = AgentNodes.builder("finish")
			.inputType(Assessment.class)
			.outputType(ClaimDecision.class)
			.action((assessment, ctx) -> new ClaimDecision(statusOf(assessment.verdict()), assessment, null, null))
			.build();

		// 첫 실행은 여기서 InteractionRequiredException으로 멈추고, 재개되면 관리자 결정을 그대로 돌려준다.
		Node<Assessment, ManagerDecision> managerApproval = AgentNodes.interrupt("managerApproval",
				Assessment.class, ManagerDecision.class, (assessment) -> new ApprovalRequest(question(assessment), assessment));

		Node<ManagerDecision, ClaimDecision> applyDecision = AgentNodes.builder("applyDecision")
			.inputType(ManagerDecision.class)
			.outputType(ClaimDecision.class)
			.action((decision, ctx) -> {
				Assessment assessment = ctx.getStorage().get(ASSESSMENT);
				ClaimStatus status = decision.approved() ? ClaimStatus.APPROVED : ClaimStatus.REJECTED;
				return new ClaimDecision(status, assessment, null, null);
			})
			.build();

		// 체크포인트는 노드가 끝난 뒤에 저장되므로, 결제 직후 체크포인트 전에 죽으면 재시도/재개 때 pay가 다시 실행된다.
		// 그래서 실행 ID를 멱등성 키로 써서 ERP 쪽에서 중복 결제를 막는다.
		Node<ClaimDecision, ClaimDecision> pay = AgentNodes.builder("pay")
			.inputType(ClaimDecision.class)
			.outputType(ClaimDecision.class)
			.action((decision, ctx) -> {
				ClaimRequest request = ctx.getStorage().get(CLAIM_REQUEST);
				Caller caller = ctx.requireAttribute(AgentAttributes.CALLER);
				ExtractedExpense e = decision.assessment().extracted();
				PaymentReceipt receipt = this.erpClient.requestPayment(new PaymentCommand(ctx.getRunId().runId(),
						request.claimId(), caller.employeeId(), e.amount(), e.currency()));
				return new ClaimDecision(ClaimStatus.PAID, decision.assessment(), decision.approvalQuestion(),
						receipt.paymentId());
			})
			.build();

		Graph<ClaimRequest, ClaimDecision> graph = Graph.builder()
			.inputType(ClaimRequest.class)
			.outputType(ClaimDecision.class)
			.build((g) -> g.edge(g.start, accept)
				.edge(accept, extract)
				.edge(extract, evaluate)
				// 간선은 추가한 순서대로 검사하므로 조건 간선을 기본 간선보다 먼저 둔다.
				.conditionalEdge(evaluate, managerApproval, (a) -> a.verdict() == Verdict.NEEDS_APPROVAL)
				.edge(evaluate, finish)
				.edge(managerApproval, applyDecision)
				.conditionalEdge(applyDecision, pay, (d) -> d.status() == ClaimStatus.APPROVED)
				.edge(applyDecision, g.end)
				.conditionalEdge(finish, pay, (d) -> d.status() == ClaimStatus.APPROVED)
				.edge(finish, g.end)
				.edge(pay, g.end));

		var builder = ModelGraphAgent.builder(graph, this.chatModel)
			.instructions(read(this.extractPrompt))
			.tools(this.merchantTools, this.claimHistoryTools)
			// 신원은 저장된 청구 행에서 얻는다. HTTP 호출자나 모델이 넘긴 값은 쓰지 않는다.
			.attribute(AgentAttributes.CALLER,
					(ctx) -> new Caller(
							this.claimRepository.findClaimant(UUID.fromString(ctx.getRunId().runId()))))
			.attribute(GraphWalker.MAX_ITERATIONS, (ctx) -> MAX_ITERATIONS);
		innerInterceptors.forEach(builder::interceptor);
		builder.enable(new CheckpointFeature(store));
		builder.interceptor(this.piiMaskingInterceptor);
		builder.enable(this.auditTrailFeature);
		this.listeners.orderedStream().forEach(builder::listener);
		return builder.build();
	}

	private static String question(Assessment assessment) {
		ExtractedExpense e = assessment.extracted();
		StringBuilder text = new StringBuilder("다음 경비 청구를 승인하시겠습니까? 금액 ").append(e.amount())
			.append(' ')
			.append(e.currency())
			.append(", 가맹점 ")
			.append(e.merchant())
			.append(", 사용 시각 ")
			.append(e.spentAt())
			.append('.');
		assessment.reasons().forEach((reason) -> text.append("\n- ").append(reason.message()));
		return text.toString();
	}

	private static String read(Resource resource) {
		try {
			return resource.getContentAsString(StandardCharsets.UTF_8);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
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
