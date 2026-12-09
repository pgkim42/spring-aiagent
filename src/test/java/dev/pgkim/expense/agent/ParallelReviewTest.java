package dev.pgkim.expense.agent;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.domain.CardTransaction;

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
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 승인 전 병렬 검토(LLM 정책 검토 + 결정적 승인 질문) 통합 테스트. 검토는 승인이 필요한 건에서만 돈다. 검토 모델은
 * {@code models.reviewer()}로 따로 스크립트된다.
 */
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

	/** 모델이 읽을 값({@code extraction})을 스크립트하고, 같은 값의 카드 승인 건으로 신청한다. */
	private ResultActions submit(String extraction, String receiptText) throws Exception {
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);
		return mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, receiptText)));
	}

	private static int uniqueAmount(int base) {
		return base + SEQ.incrementAndGet() * 10;
	}

	private static String idOf(ResultActions result) throws Exception {
		return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("id").asString();
	}

	/** 서브에이전트와 병렬 갈래 안에서 남은 감사 경로. 최상위 노드는 경로가 빈 문자열이다. */
	private List<String> auditPaths(ResultActions result) throws Exception {
		return jdbc.sql("select path from agent_audit_event where run_id = ? and path is not null")
			.param(idOf(result))
			.query(String.class)
			.list();
	}

	private List<String> completedNodes(ResultActions result) throws Exception {
		return jdbc.sql("select name from agent_audit_event where run_id = ? and event_type = 'NODE_COMPLETED'")
			.param(idOf(result))
			.query(String.class)
			.list();
	}

	@Test
	void autoApprovedClaimSkipsTheReviewer() throws Exception {
		String merchant = "자동택시-" + UUID.randomUUID();
		int amount = uniqueAmount(10_000);
		String extraction = reply(amount, merchant, "TAXI", "[]", "08:10:00");

		ResultActions result = submit(extraction, "택시 영수증 " + merchant + " " + amount + "원")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"))
			.andExpect(jsonPath("$.reviewNotes", nullValue()));

		assertThat(completedNodes(result)).contains("evaluate", "finish", "pay")
			.doesNotContain("review", "policy", "question", "prepareApproval");
		assertThat(models.reviewer().prompts()).isEmpty();
	}

	@Test
	void reviewNotesReachTheApprovalQuestion() throws Exception {
		String merchant = "병렬식당-" + UUID.randomUUID();
		int amount = uniqueAmount(250_000);
		String extraction = reply(amount, merchant, "MEAL", "[\"김철수\"]", "19:00:00");

		ResultActions result = submit(extraction, "식사 영수증 " + merchant + " " + amount + "원").andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
			.andExpect(jsonPath("$.approvalQuestion", containsString("검토 의견(테스트)")))
			.andExpect(jsonPath("$.reviewNotes.summary").value("검토 의견(테스트)"));

		List<String> paths = auditPaths(result);
		assertThat(paths).anyMatch(p -> p.startsWith("review[policy]"));
		assertThat(paths).anyMatch(p -> p.startsWith("review[question]"));
		// 검토 에이전트는 결정적 판정이 승인을 요구한 이유를 입력으로 받는다.
		assertThat(models.reviewer().prompts().get(0).getInstructions().stream().map(Message::getText))
			.anyMatch(t -> t != null && t.contains("승인이 필요한 이유") && t.contains("한도 50,000원 초과"));
	}

	@Test
	void reviewerFailureStillLeavesTheApprovalQuestion() throws Exception {
		models.reviewer().alwaysFail();
		String merchant = "실패식당-" + UUID.randomUUID();
		int amount = uniqueAmount(260_000);
		String extraction = reply(amount, merchant, "MEAL", "[\"김철수\"]", "19:10:00");

		submit(extraction, "식사 영수증 " + merchant + " " + amount + "원").andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
			.andExpect(jsonPath("$.reviewNotes", nullValue()))
			.andExpect(jsonPath("$.approvalQuestion", containsString("한도 50,000원 초과")))
			.andExpect(jsonPath("$.approvalQuestion", not(containsString("정책 검토 의견"))));
		assertThat(models.reviewer().prompts()).isNotEmpty();
	}

	@Test
	void reviewerPromptsNeverContainRawCardNumber() throws Exception {
		String merchant = "카드식당-" + UUID.randomUUID();
		int amount = uniqueAmount(270_000);
		String extraction = reply(amount, merchant, "MEAL", "[\"김철수\"]", "19:20:00");

		submit(extraction, "식사 영수증 " + merchant + " " + amount + "원 카드 " + RAW_CARD).andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));

		List<Prompt> prompts = models.reviewer().prompts();
		assertThat(prompts).isNotEmpty();
		assertThat(prompts.stream().flatMap(p -> p.getInstructions().stream()).map(Message::getText))
			.noneMatch(t -> t != null && t.contains(RAW_CARD));
	}

}
