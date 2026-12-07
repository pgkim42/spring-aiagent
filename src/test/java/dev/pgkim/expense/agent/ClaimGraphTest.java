package dev.pgkim.expense.agent;

import java.util.List;

import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;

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
class ClaimGraphTest {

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

	private static String texts(Message message) {
		if (message instanceof ToolResponseMessage tool) {
			return tool.getResponses().toString();
		}
		return String.valueOf(message.getText());
	}

	@Test
	void toolCallLoopRunsInsideExtractSubgraphBeforeEvaluate() throws Exception {
		model.replyWithToolCall("lookupMerchant", "{\"name\":\"카카오T\"}");
		model.reply(finalJson(12100, "카카오T", "TAXI", "[]", "null"));

		submit("alice", "택시 graph-loop 12,100원", null)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"));

		assertThat(model.getPrompts()).hasSize(2);
		List<Message> second = model.getPrompts().get(1).getInstructions();
		assertThat(second).anyMatch(m -> m instanceof ToolResponseMessage && texts(m).contains("TAXI"));

		List<String> paths = recorder.paths();
		int firstExtract = -1;
		int evaluate = -1;
		for (int i = 0; i < paths.size(); i++) {
			if (firstExtract < 0 && paths.get(i).startsWith("extract/")) {
				firstExtract = i;
			}
			if (evaluate < 0 && paths.get(i).contains("evaluate")) {
				evaluate = i;
			}
		}
		assertThat(firstExtract).as("paths=%s", paths).isGreaterThanOrEqualTo(0);
		assertThat(evaluate).as("paths=%s", paths).isGreaterThanOrEqualTo(0);
		assertThat(firstExtract).isLessThan(evaluate);
	}

	@Test
	void sameMerchantAmountAndTimeTwiceIsSuspectedDuplicate() throws Exception {
		String json = finalJson(13370, "중복택시", "TAXI", "[]", "null");
		model.reply(json);
		submit("alice", "택시 duplicate-first 13,370원", null)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"));

		model.reply(json);
		submit("alice", "택시 duplicate-second 13,370원 재제출", null)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
			.andExpect(jsonPath("$.reasons[*].code").value(org.hamcrest.Matchers.hasItem("DUPLICATE_SUSPECTED")));
	}

	@Test
	void nullTextFromModelIsUnknownNotFailure() throws Exception {
		model.reply("{\"amount\":24000,\"currency\":\"null\",\"spentAt\":\"null\",\"merchant\":\"null\","
				+ "\"category\":\"MEAL\",\"attendees\":[],\"note\":null}");

		submit("alice", "TOTAL 24.000", null)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("NEEDS_INFO"))
			.andExpect(jsonPath("$.extracted.spentAt").doesNotExist())
			.andExpect(jsonPath("$.extracted.merchant").doesNotExist());
	}

}
