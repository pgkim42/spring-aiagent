package dev.pgkim.expense.agent;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.agent.review.PolicyNotes;
import dev.pgkim.expense.agent.review.RequiredBranchesPolicy;
import dev.pgkim.expense.agent.review.ReviewBundle;
import dev.pgkim.expense.agent.tools.ClaimHistoryTools;
import dev.pgkim.expense.agent.tools.MerchantTools;
import dev.pgkim.expense.agent.tools.PolicyTools;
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
import org.springframework.ai.agent.ExecutionContextPropagation;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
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

/**
 * 경비 청구 에이전트 그래프를 만든다. 체크포인트 저장소만 호출자가 고른다.
 *
 * <p>
 * 최상위는 모델이 없는 {@link GraphAgent}다. 오케스트레이터가 모델을 들고 있으면 모든 노드가 모델 권한(툴)을 물려받는다.
 * 모델이 필요한 일(추출, 정책 검토)은 각각 서브에이전트로 떼어 내 자기 툴만 갖게 하고(최소 권한),
 * 결제({@code pay})는 어떤 에이전트의 툴도 아닌 그래프의 일반 노드로만 존재한다.
 */
@Component
public class ClaimAgentFactory {

	private static final Key<ClaimRequest> CLAIM_REQUEST = Key.of("claimRequest", ClaimRequest.class);

	private static final Key<Assessment> ASSESSMENT = Key.of("assessment", Assessment.class);

	private static final Key<ExtractedExpense> EXTRACTED = Key.of("extracted", ExtractedExpense.class);

	private static final Key<PolicyNotes> REVIEW_NOTES = Key.of("reviewNotes", PolicyNotes.class);

	/** 오케스트레이터 그래프가 한 번의 실행에서 밟을 수 있는 최대 스텝 수. 초과하면 실행이 실패한다. */
	private static final int MAX_ITERATIONS = 60;

	/** 정책 검토 서브에이전트의 툴 호출 루프 상한. 부가 의견용이라 추출보다 작게 둔다. */
	private static final int REVIEWER_MAX_ITERATIONS = 10;

	/** 승인 전 병렬 검토 전체 제한 시간. 넘기면 정책 의견 없이 승인 질문만으로 진행한다. */
	private static final Duration REVIEW_TIMEOUT = Duration.ofSeconds(30);

	private final ChatModel chatModel;

	private final Resource extractPrompt;

	private final Resource policyReviewPrompt;

	private final MerchantTools merchantTools;

	private final PolicyTools policyTools;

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
			@Value("classpath:prompts/policy-review-system.st") Resource policyReviewPrompt,
			MerchantTools merchantTools, ClaimHistoryTools claimHistoryTools, PolicyTools policyTools,
			ClaimRepository claimRepository,
			PolicyRepository policyRepository, PolicyEvaluator policyEvaluator, DuplicateDetector duplicateDetector,
			ObjectProvider<AgentListener<?>> listeners, FakeErpClient erpClient,
			PiiMaskingInterceptor piiMaskingInterceptor, AuditTrailFeature auditTrailFeature) {
		this.piiMaskingInterceptor = piiMaskingInterceptor;
		this.auditTrailFeature = auditTrailFeature;
		this.chatModel = chatModel;
		this.extractPrompt = extractPrompt;
		this.policyReviewPrompt = policyReviewPrompt;
		this.merchantTools = merchantTools;
		this.policyTools = policyTools;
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
		// 서브에이전트에는 CheckpointFeature/SessionFeature를 켜지 않는다(최상위 에이전트에만 켠다).
		// 최상위의 인터셉터·기능(PII 마스킹, 감사)은 서브에이전트에도 적용된다.
		Agent<ClaimRequest, ExtractedExpense> extractor = ModelGraphAgent
			.builder(ToolCallLoop.builder()
				.inputType(ClaimRequest.class, ClaimMessages::userMessage)
				.outputType(ExtractedExpense.class)
				.build(), this.chatModel)
			.instructions(read(this.extractPrompt))
			// 최소 권한: 추출 에이전트는 가맹점 조회와 본인 이력 조회 툴만 가진다.
			.tools(this.merchantTools, this.claimHistoryTools)
			.build();

		// 판정 사유까지 받아서 "왜 승인이 필요한지"에 맞춘 의견을 쓴다.
		Agent<Assessment, PolicyNotes> policyReviewer = ModelGraphAgent
			.builder(ToolCallLoop.builder()
				.inputType(Assessment.class, ClaimAgentFactory::policyReviewMessage)
				.outputType(PolicyNotes.class)
				.build(), this.chatModel)
			.instructions(read(this.policyReviewPrompt))
			// 최소 권한: 정책 검토 에이전트는 규정 조회 툴만 가진다.
			.tools(this.policyTools)
			.build();

		Node<ClaimRequest, ClaimRequest> accept = AgentNodes.builder("accept")
			.inputType(ClaimRequest.class)
			.outputType(ClaimRequest.class)
			.action((request, ctx) -> {
				// 병렬 갈래의 컨텍스트는 저장소가 따로이므로 실행 전체가 공유할 값은 루트 저장소에 둔다.
				ctx.getRoot().getStorage().set(CLAIM_REQUEST, request);
				return request;
			})
			.build();

		// DELEGATED(서브에이전트 노드의 기본값): 추출은 순차 단계라 부모 컨텍스트를 그대로 넘겨받는다.
		Node<ClaimRequest, ExtractedExpense> extract = AgentNodes.subAgent("extract", extractor);

		Node<ExtractedExpense, ExtractedExpense> keep = AgentNodes.builder("keep")
			.inputType(ExtractedExpense.class)
			.outputType(ExtractedExpense.class)
			.action((extracted, ctx) -> {
				ctx.getRoot().getStorage().set(EXTRACTED, extracted);
				return extracted;
			})
			.build();

		// 결정적 중복 검사. 읽기 전용이고 모델을 쓰지 않으므로 항상 같은 결과를 낸다. 판정의 입력이라 판정 전에 돈다.
		Node<ExtractedExpense, DuplicateCheck> duplicate = AgentNodes.builder("duplicate")
			.inputType(ExtractedExpense.class)
			.outputType(DuplicateCheck.class)
			.action((extracted, ctx) -> {
				ClaimRequest request = ctx.getRoot().getStorage().get(CLAIM_REQUEST);
				Caller caller = ctx.requireAttribute(AgentAttributes.CALLER);
				return this.duplicateDetector.check(caller.employeeId(), request.claimId(), extracted);
			})
			.build();

		// LLM 의견(PolicyNotes)은 참고용일 뿐이다. 판정은 아래에서 결정적 코드만으로 내린다.
		Node<DuplicateCheck, Assessment> evaluate = AgentNodes.builder("evaluate")
			.inputType(DuplicateCheck.class)
			.outputType(Assessment.class)
			.action((dup, ctx) -> {
				ExtractedExpense extracted = ctx.getRoot().getStorage().get(EXTRACTED);
				ClaimRequest request = ctx.getRoot().getStorage().get(CLAIM_REQUEST);
				Assessment assessment;
				List<Reason> violations = violations(extracted);
				if (!violations.isEmpty()) {
					assessment = new Assessment(extracted, Verdict.NEEDS_INFO, violations);
				}
				else {
					ExpensePolicy policyRow = (extracted.category() == null) ? null
							: this.policyRepository.findByCategory(extracted.category()).orElse(null);
					assessment = this.policyEvaluator.evaluate(extracted, policyRow, dup, request.referenceDate());
				}
				// 재개 후 applyDecision이 판정 결과를 꺼내 쓸 수 있도록 실행 저장소에 남긴다.
				ctx.getRoot().getStorage().set(ASSESSMENT, assessment);
				return assessment;
			})
			.build();

		// 정책 검토를 거치지 않은 건이라 검토 의견이 없다.
		Node<Assessment, ClaimDecision> finish = AgentNodes.builder("finish")
			.inputType(Assessment.class)
			.outputType(ClaimDecision.class)
			.action((assessment, ctx) -> new ClaimDecision(statusOf(assessment.verdict()), assessment, null, null))
			.build();

		// 정책 검토는 승인이 필요한 건에서만 돈다. 자동 처리되는 건은 의견을 읽을 사람이 없으므로 모델을 부르지 않는다.
		// FORKED: 병렬 갈래는 스레드마다 컨텍스트를 갈라 쓴다(DELEGATED는 병렬에서 거부된다). 부모 속성은 상속된다.
		// 주의: MDC·SecurityContext 같은 ThreadLocal은 갈래 스레드(가상 스레드)로 전파되지 않는다.
		Node<Assessment, PolicyNotes> policy = AgentNodes.subAgent("policy", policyReviewer,
				ExecutionContextPropagation.FORKED.mutate()
					.attributeValue(GraphWalker.MAX_ITERATIONS, REVIEWER_MAX_ITERATIONS)
					.build());

		// 결정적 승인 질문. 검토 모델이 죽어도 관리자는 이 질문으로 판단할 수 있어야 한다.
		Node<Assessment, String> question = AgentNodes.builder("question")
			.inputType(Assessment.class)
			.outputType(String.class)
			.action((assessment, ctx) -> question(assessment))
			.build();

		// 병렬 노드는 체크포인트 입장에서 원자적이다. 검토 도중 죽으면 재개 시 두 갈래가 모두 다시 돈다.
		// 두 갈래 모두 읽기 전용이라 다시 돌려도 안전하다. 인덱스 1(승인 질문)은 필수, 0(정책 의견)은 선택이다.
		List<Node<Assessment, ? extends Object>> reviewBranches = List.of(policy, question);
		Node<Assessment, ReviewBundle> review = AgentNodes.parallel("review", reviewBranches,
				new RequiredBranchesPolicy(1, 0).withTimeout(REVIEW_TIMEOUT),
				(outputs) -> new ReviewBundle((PolicyNotes) outputs.get(0), (String) outputs.get(1)),
				ReviewBundle.class);

		// 이 노드 이름은 승인 대기 체크포인트에 "마지막으로 끝난 노드"로 남는다. 바꾸면 기존 대기 건을 재개할 수 없다.
		// 인터럽트 페이로드 함수는 입력만 받으므로, 검토 의견을 저장하고 승인 요청을 이 노드에서 만든다.
		Node<ReviewBundle, ApprovalRequest> prepareApproval = AgentNodes.builder("prepareApproval")
			.inputType(ReviewBundle.class)
			.outputType(ApprovalRequest.class)
			.action((bundle, ctx) -> {
				Assessment assessment = ctx.getRoot().getStorage().get(ASSESSMENT);
				PolicyNotes notes = bundle.notes();
				if (notes == null) {
					return new ApprovalRequest(bundle.question(), assessment, null);
				}
				ctx.getRoot().getStorage().set(REVIEW_NOTES, notes);
				return new ApprovalRequest(bundle.question() + "\n정책 검토 의견(참고용): " + notes.summary(), assessment,
						notes);
			})
			.build();

		// 첫 실행은 여기서 InteractionRequiredException으로 멈추고, 재개되면 관리자 결정을 그대로 돌려준다.
		Node<ApprovalRequest, ManagerDecision> managerApproval = AgentNodes.interrupt("managerApproval",
				ApprovalRequest.class, ManagerDecision.class, (request) -> request);

		Node<ManagerDecision, ClaimDecision> applyDecision = AgentNodes.builder("applyDecision")
			.inputType(ManagerDecision.class)
			.outputType(ClaimDecision.class)
			.action((decision, ctx) -> {
				Assessment assessment = ctx.getRoot().getStorage().get(ASSESSMENT);
				ClaimStatus status = decision.approved() ? ClaimStatus.APPROVED : ClaimStatus.REJECTED;
				return new ClaimDecision(status, assessment, null,
						ctx.getRoot().getStorage().getOrNull(REVIEW_NOTES));
			})
			.build();

		// 체크포인트는 노드가 끝난 뒤에 저장되므로, 결제 직후 체크포인트 전에 죽으면 재시도/재개 때 pay가 다시 실행된다.
		// 그래서 실행 ID를 멱등성 키로 써서 ERP 쪽에서 중복 결제를 막는다.
		Node<ClaimDecision, ClaimDecision> pay = AgentNodes.builder("pay")
			.inputType(ClaimDecision.class)
			.outputType(ClaimDecision.class)
			.action((decision, ctx) -> {
				ClaimRequest request = ctx.getRoot().getStorage().get(CLAIM_REQUEST);
				Caller caller = ctx.requireAttribute(AgentAttributes.CALLER);
				ExtractedExpense e = decision.assessment().extracted();
				PaymentReceipt receipt = this.erpClient.requestPayment(new PaymentCommand(ctx.getRunId().runId(),
						request.claimId(), caller.employeeId(), e.amount(), e.currency()));
				return new ClaimDecision(ClaimStatus.PAID, decision.assessment(), receipt.paymentId(),
						decision.reviewNotes());
			})
			.build();

		Graph<ClaimRequest, ClaimDecision> graph = Graph.builder()
			.inputType(ClaimRequest.class)
			.outputType(ClaimDecision.class)
			.build((g) -> g.edge(g.start, accept)
				.edge(accept, extract)
				.edge(extract, keep)
				.edge(keep, duplicate)
				.edge(duplicate, evaluate)
				// 간선은 추가한 순서대로 검사하므로 조건 간선을 기본 간선보다 먼저 둔다.
				.conditionalEdge(evaluate, review, (a) -> a.verdict() == Verdict.NEEDS_APPROVAL)
				.edge(evaluate, finish)
				.edge(review, prepareApproval)
				.edge(prepareApproval, managerApproval)
				.edge(managerApproval, applyDecision)
				.conditionalEdge(applyDecision, pay, (d) -> d.status() == ClaimStatus.APPROVED)
				.edge(applyDecision, g.end)
				.conditionalEdge(finish, pay, (d) -> d.status() == ClaimStatus.APPROVED)
				.edge(finish, g.end)
				.edge(pay, g.end));

		// 모델이 없는 GraphAgent: 노드는 일반 노드, 서브에이전트, 인터럽트, 병렬 노드만 쓴다.
		var builder = GraphAgent.builder(graph)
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

	/** 정책 검토 에이전트에 넘길 입력. 추출 결과와 승인이 필요한 이유를 한국어 문장으로 풀어 쓴다. */
	private static String policyReviewMessage(Assessment assessment) {
		ExtractedExpense e = assessment.extracted();
		StringBuilder text = new StringBuilder("금액: %s %s\n사용 시각: %s\n가맹점: %s\n카테고리: %s\n참석자: %s".formatted(e.amount(),
				e.currency(), e.spentAt(), e.merchant(), e.category(),
				e.attendeesOrEmpty().isEmpty() ? "없음" : String.join(", ", e.attendeesOrEmpty())));
		text.append("\n승인이 필요한 이유:");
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
