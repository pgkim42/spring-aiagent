package dev.pgkim.expense.agent;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
public class ClaimAgentConfig {

	@Bean("claimAgent")
	Agent<ClaimRequest, ClaimDecision> claimAgent(ClaimAgentFactory factory, CheckpointStore checkpointStore) {
		return factory.create(checkpointStore);
	}

}
