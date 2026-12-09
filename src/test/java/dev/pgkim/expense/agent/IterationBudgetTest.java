package dev.pgkim.expense.agent;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.NodePathRecorder.RecordingNodeListener;
import dev.pgkim.expense.domain.CardTransaction;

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
class IterationBudgetTest {

	@Autowired
	JdbcClient jdbc;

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

	private ResultActions submit(String user, CardTransaction card, String receiptText, String memo) throws Exception {
		return mvc.perform(post("/api/claims").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, receiptText, memo)));
	}

	private static String finalJson(int amount, String merchant, String category, String attendees, String note) {
		return "{\"amount\":" + amount + ",\"currency\":\"KRW\",\"spentAt\":\"2026-12-04T08:10:00\",\"merchant\":\""
				+ merchant + "\",\"category\":\"" + category + "\",\"attendees\":" + attendees + ",\"note\":" + note + "}";
	}

	@Test
	void endlessToolCallsHitTheIterationLimit() throws Exception {
		for (int i = 0; i < 40; i++) {
			model.replyWithToolCall("lookupMerchant", "{\"name\":\"루프\"}");
		}
		String receipt = "영수증 iteration-budget-loop 14,000원";

		CardTransaction card = TestCards.issue(jdbc, "alice", new BigDecimal("14000"), "KRW",
				LocalDateTime.of(2026, 12, 4, 8, 10), "루프가맹점");
		submit("alice", card, receipt, null)
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.type").value("/problems/agent-iteration-limit"));

		List<String> statuses = jdbc.sql("select status from expense_claim where receipt_text = :text")
			.param("text", receipt)
			.query(String.class)
			.list();
		assertThat(statuses).containsExactly("FAILED");
	}

}
