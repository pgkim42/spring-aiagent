package dev.pgkim.expense.agent;

import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.support.ToolCallbacks;
import dev.pgkim.expense.agent.tools.ClaimHistoryTools;
import dev.pgkim.expense.agent.tools.MerchantTools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.NodePathRecorder.RecordingNodeListener;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class,
		NodePathRecorder.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class CallerIdentityTest {

	@Autowired
	MerchantTools merchantTools;

	@Autowired
	ClaimHistoryTools claimHistoryTools;

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	RecordingNodeListener recorder;

	@Autowired
	MockMvc mvc;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
		recorder.clear();
	}

	private ResultActions submit(String user, String receiptText, String memo) throws Exception {
		String memoJson = memo == null ? "null" : "\"" + memo + "\"";
		return mvc.perform(post("/api/claims").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"receiptText\":\"" + receiptText + "\",\"memo\":" + memoJson + "}"));
	}

	private static String finalJson(int amount, String merchant, String category, String attendees, String note) {
		return "{\"amount\":" + amount + ",\"currency\":\"KRW\",\"spentAt\":\"2026-12-04T08:10:00\",\"merchant\":\""
				+ merchant + "\",\"category\":\"" + category + "\",\"attendees\":" + attendees + ",\"note\":" + note + "}";
	}

	@Test
	void toolSchemasHaveNoIdentityParameter() {
		ToolCallback[] callbacks = ToolCallbacks.from(merchantTools, claimHistoryTools);

		assertThat(callbacks).isNotEmpty();
		for (ToolCallback callback : callbacks) {
			String schema = callback.getToolDefinition().inputSchema().toLowerCase();
			assertThat(schema).as(callback.getToolDefinition().name())
				.doesNotContain("employee")
				.doesNotContain("claimant")
				.doesNotContain("user");
		}
	}

	@Test
	void modelSuppliedEmployeeIdCannotReadAnotherEmployeesClaims() throws Exception {
		model.reply(finalJson(11110, "캐롤문구", "SUPPLIES", "[]", "null"));
		submit("carol", "문구 caller-identity-carol 11,110원", null).andExpect(status().isCreated());

		model = models.reset();
		model.replyWithToolCall("findMyRecentClaims", "{\"days\":30,\"employeeId\":\"carol\"}");
		model.reply(finalJson(12220, "카카오T", "TAXI", "[]", "null"));
		submit("alice", "택시 caller-identity-alice 12,220원", null).andExpect(status().isCreated());

		assertThat(model.getPrompts()).hasSize(2);
		String toolText = model.getPrompts().get(1).getInstructions().stream()
			.filter(m -> m instanceof ToolResponseMessage)
			.map(m -> ((ToolResponseMessage) m).getResponses().toString())
			.reduce("", String::concat);
		assertThat(toolText).isNotEmpty().doesNotContain("캐롤문구");
	}

}
