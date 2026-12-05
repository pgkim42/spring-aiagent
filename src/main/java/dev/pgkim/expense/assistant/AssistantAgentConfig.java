package dev.pgkim.expense.assistant;

import dev.pgkim.expense.agent.AgentAttributes;
import dev.pgkim.expense.agent.Caller;
import dev.pgkim.expense.observability.AuditTrailFeature;
import dev.pgkim.expense.observability.PiiMaskingInterceptor;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.session.SessionFeature;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

@Configuration(proxyBeanMethods = false)
class AssistantAgentConfig {

	private static final int COMPACT_AFTER_TURNS = 20;

	private static final int KEEP_LAST_TURNS = 10;

	@Bean("assistantAgent")
	Agent<String, String> assistantAgent(ChatModel chatModel, MyClaimsTools tools, SessionService sessionService,
			PiiMaskingInterceptor masking, AuditTrailFeature audit,
			@Value("classpath:prompts/assistant-system.st") Resource prompt) {
		ChatClient chatClient = ChatClient.builder(chatModel).defaultSystem(prompt).defaultTools(tools).build();
		return ChatClientAgent.builder(chatClient)
			.name("assistant")
			.attribute(AgentAttributes.CALLER, (ctx) -> new Caller(usernameFrom(ctx.getRunId().sessionId())))
			.enable(new SessionFeature(sessionService, new TurnCountTrigger(COMPACT_AFTER_TURNS),
					WindowCompactionStrategy.builder().lastTurns(KEEP_LAST_TURNS).build()))
			.interceptor(masking)
			.enable(audit)
			.build();
	}

	/** 세션 id는 {@code assistant:<username>} 형식이다. */
	private static String usernameFrom(String sessionId) {
		if (sessionId == null || !sessionId.startsWith(AssistantController.SESSION_PREFIX)) {
			throw new IllegalStateException("도우미 세션 id 형식이 올바르지 않습니다");
		}
		return sessionId.substring(AssistantController.SESSION_PREFIX.length());
	}

}
