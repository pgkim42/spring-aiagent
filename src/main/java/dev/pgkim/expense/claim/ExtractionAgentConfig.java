package dev.pgkim.expense.claim;

import dev.pgkim.expense.domain.ExtractedExpense;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

@Configuration(proxyBeanMethods = false)
class ExtractionAgentConfig {

	@Bean
	Agent<String, ExtractedExpense> extractionAgent(ChatModel chatModel,
			@Value("classpath:prompts/extract-system.st") Resource prompt) {
		return ChatClientAgent.of(ChatClient.builder(chatModel).defaultSystem(prompt).build(), ExtractedExpense.class);
	}

}
