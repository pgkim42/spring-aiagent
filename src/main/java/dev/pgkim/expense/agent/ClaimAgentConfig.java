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

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentListener;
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
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

@Configuration(proxyBeanMethods = false)
public class ClaimAgentConfig {

	private static final Key<ClaimRequest> CLAIM_REQUEST = Key.of("claimRequest", ClaimRequest.class);

	/** 한 번의 실행에서 그래프가 밟을 수 있는 최대 스텝 수. 초과하면 실행이 실패한다. */
	private static final int MAX_ITERATIONS = 30;

	@Bean("claimAgent")
	Agent<ClaimRequest, ClaimDecision> claimAgentBean(ChatModel chatModel,
			@Value("classpath:prompts/extract-system.st") Resource extractPrompt, MerchantTools merchantTools,
			ClaimHistoryTools claimHistoryTools, ClaimRepository claimRepository, PolicyRepository policyRepository,
			PolicyEvaluator policyEvaluator, DuplicateDetector duplicateDetector,
			ObjectProvider<AgentListener<?>> listeners) {
		return claimAgent(chatModel, extractPrompt, merchantTools, claimHistoryTools, claimRepository,
				policyRepository, policyEvaluator, duplicateDetector, listeners.orderedStream().toList());
	}

	public static Agent<ClaimRequest, ClaimDecision> claimAgent(ChatModel chatModel, Resource extractPrompt,
			MerchantTools merchantTools, ClaimHistoryTools claimHistoryTools, ClaimRepository claimRepository,
			PolicyRepository policyRepository, PolicyEvaluator policyEvaluator, DuplicateDetector duplicateDetector,
			List<AgentListener<?>> listeners) {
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
				List<Reason> violations = violations(extracted);
				if (!violations.isEmpty()) {
					return new Assessment(extracted, Verdict.NEEDS_INFO, violations);
				}
				ExpensePolicy policy = (extracted.category() == null) ? null
						: policyRepository.findByCategory(extracted.category()).orElse(null);
				DuplicateCheck duplicate = duplicateDetector.check(caller.employeeId(), request.claimId(), extracted);
				return policyEvaluator.evaluate(extracted, policy, duplicate, request.referenceDate());
			})
			.build();

		Node<Assessment, ClaimDecision> finish = AgentNodes.builder("finish")
			.inputType(Assessment.class)
			.outputType(ClaimDecision.class)
			.action((assessment, ctx) -> new ClaimDecision(statusOf(assessment.verdict()), assessment, null, null))
			.build();

		Graph<ClaimRequest, ClaimDecision> graph = Graph.builder()
			.inputType(ClaimRequest.class)
			.outputType(ClaimDecision.class)
			.build((g) -> g.edge(g.start, accept)
				.edge(accept, extract)
				.edge(extract, evaluate)
				.edge(evaluate, finish)
				.edge(finish, g.end));

		var builder = ModelGraphAgent.builder(graph, chatModel)
			.instructions(read(extractPrompt))
			.tools(merchantTools, claimHistoryTools)
			// 신원은 저장된 청구 행에서 얻는다. HTTP 호출자나 모델이 넘긴 값은 쓰지 않는다.
			.attribute(AgentAttributes.CALLER,
					(ctx) -> new Caller(claimRepository.findClaimant(UUID.fromString(ctx.getRunId().runId()))))
			.attribute(GraphWalker.MAX_ITERATIONS, (ctx) -> MAX_ITERATIONS);
		listeners.forEach(builder::listener);
		return builder.build();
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
