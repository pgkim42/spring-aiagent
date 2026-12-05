package dev.pgkim.expense.agent;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 병렬 검토(LLM 정책 검토 + 결정적 중복 검사) 통합 테스트. 검토 모델은 {@code models.reviewer()}로 따로 스크립트된다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ParallelReviewTest {

	private static final String RAW_CARD = "1234-5678-9012-3456";

	private static final AtomicInteger SEQ = new AtomicInteger();

	private static final JsonMapper JSON = JsonMapper.builder().build();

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

	private static String reply(int amount, String merchant, String category, String attendees, String time) {
		return """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T%s","merchant":"%s","category":"%s","attendees":%s,"note":null}"""
			.formatted(amount, time, merchant, category, attendees);
	}

	private ResultActions submit(String receiptText) throws Exception {
		return mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"receiptText":"%s"}""".formatted(receiptText)));
	}

	private static int uniqueAmount(int base) {
		return base + SEQ.incrementAndGet() * 10;
	}

	@Test
	void autoApprovedClaimRunsBothReviewBranchesAndKeepsNotes() throws Exception {
		String merchant = "병렬택시-" + UUID.randomUUID();
		int amount = uniqueAmount(10_000);
		model.reply(reply(amount, merchant, "TAXI", "[]", "08:10:00"));

		ResultActions result = submit("택시 영수증 " + merchant + " " + amount + "원")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"))
			.andExpect(jsonPath("$.reviewNotes.summary").value("검토 의견(테스트)"));

		String id = JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("id").asString();
		List<String> paths = jdbc.sql("select path from agent_audit_event where run_id = ? and path is not null")
			.param(id)
			.query(String.class)
			.list();
		assertThat(paths).anyMatch(p -> p.startsWith("review[policy]"));
		assertThat(paths).anyMatch(p -> p.startsWith("review[duplicate]"));
		assertThat(models.reviewer().prompts()).isNotEmpty();
	}

	@Test
	void reviewerFailureDoesNotBlockTheDecision() throws Exception {
		models.reviewer().alwaysFail();
		String merchant = "실패택시-" + UUID.randomUUID();
		int amount = uniqueAmount(11_000);
		model.reply(reply(amount, merchant, "TAXI", "[]", "08:20:00"));

		submit("택시 영수증 " + merchant + " " + amount + "원").andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"))
			.andExpect(jsonPath("$.reviewNotes", nullValue()));
		assertThat(models.reviewer().prompts()).isNotEmpty();
	}

	@Test
	void reviewNotesReachTheApprovalQuestion() throws Exception {
		String merchant = "병렬식당-" + UUID.randomUUID();
		int amount = uniqueAmount(250_000);
		model.reply(reply(amount, merchant, "MEAL", "[\"김철수\"]", "19:00:00"));

		submit("식사 영수증 " + merchant + " " + amount + "원").andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
			.andExpect(jsonPath("$.approvalQuestion", containsString("검토 의견(테스트)")))
			.andExpect(jsonPath("$.reviewNotes.summary").value("검토 의견(테스트)"));
	}

	@Test
	void reviewerPromptsNeverContainRawCardNumber() throws Exception {
		String merchant = "카드택시-" + UUID.randomUUID();
		int amount = uniqueAmount(12_000);
		model.reply(reply(amount, merchant, "TAXI", "[]", "08:30:00"));

		submit("택시 영수증 " + merchant + " " + amount + "원 카드 " + RAW_CARD).andExpect(status().isCreated());

		List<Prompt> prompts = models.reviewer().prompts();
		assertThat(prompts).isNotEmpty();
		assertThat(prompts.stream().flatMap(p -> p.getInstructions().stream()).map(Message::getText))
			.noneMatch(t -> t != null && t.contains(RAW_CARD));
	}

	@Test
	void duplicateIsStillDetectedThroughTheParallelBranch() throws Exception {
		String merchant = "중복병렬택시-" + UUID.randomUUID();
		int amount = uniqueAmount(13_000);
		String json = reply(amount, merchant, "TAXI", "[]", "08:40:00");
		model.reply(json);
		submit("택시 영수증 first " + merchant + " " + amount + "원").andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"));

		model.reply(json);
		submit("택시 영수증 second " + merchant + " " + amount + "원 재제출").andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
			.andExpect(jsonPath("$.reasons[*].code").value(hasItem("DUPLICATE_SUSPECTED")));
	}

}
