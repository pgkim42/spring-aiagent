package dev.pgkim.expense.assistant;

import java.util.UUID;

import dev.pgkim.expense.observability.PiiMasker;
import jakarta.validation.Valid;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/assistant")
class AssistantController {

	static final String SESSION_PREFIX = "assistant:";

	private final Agent<String, String> assistantAgent;

	AssistantController(@Qualifier("assistantAgent") Agent<String, String> assistantAgent) {
		this.assistantAgent = assistantAgent;
	}

	@PostMapping("/messages")
	AssistantReply message(Authentication authentication, @Valid @RequestBody AssistantMessageInput input) {
		// 세션 id는 인증 정보에서만 만든다. 요청 본문이나 헤더로 다른 직원의 세션을 고를 수 없다.
		String sessionId = SESSION_PREFIX + authentication.getName();
		String masked = PiiMasker.mask(input.message());
		String output = this.assistantAgent
			.result(masked, new RunIdentification(sessionId, UUID.randomUUID().toString()))
			.output();
		return new AssistantReply(output);
	}

}
