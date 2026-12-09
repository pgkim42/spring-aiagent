package dev.pgkim.expense.agent;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.domain.CardTransaction;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 에이전트별 최소 권한: 추출 에이전트는 가맹점·내 이력 도구만, 정책 검토 에이전트는 정책 조회 도구만 모델에 노출한다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class LeastPrivilegeTest {

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	private static Set<String> toolNames(Prompt prompt) {
		assertThat(prompt.getOptions()).isInstanceOf(ToolCallingChatOptions.class);
		return ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks()
			.stream()
			.map(cb -> cb.getToolDefinition().name())
			.collect(Collectors.toSet());
	}

	@Test
	void eachAgentSeesOnlyItsOwnTools() throws Exception {
		// 택시 한도(30,000원)를 넘겨 승인이 필요하게 만든다. 정책 검토 에이전트는 승인이 필요한 건에서만 돈다.
		String merchant = "최소권한택시-" + UUID.randomUUID();
		String extraction = """
				{"amount":34010,"currency":"KRW","spentAt":"2026-12-04T08:50:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(merchant);
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "택시 영수증 %s 34,010원".formatted(merchant))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));

		assertThat(model.getPrompts()).isNotEmpty();
		assertThat(model.getPrompts().get(0)).satisfies(p -> assertThat(toolNames(p))
			.containsExactlyInAnyOrder("lookupMerchant", "findMyRecentClaims"));

		assertThat(models.reviewer().prompts()).isNotEmpty();
		assertThat(models.reviewer().prompts().get(0))
			.satisfies(p -> assertThat(toolNames(p)).containsExactly("lookupPolicy"));
	}

}
