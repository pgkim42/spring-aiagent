package dev.pgkim.expense.assistant;

import java.util.Map;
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
import org.springframework.ai.chat.messages.ToolResponseMessage;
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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 어시스턴트 도구는 호출자(CALLER) 본인의 신청만 다룬다. 남의 신청은 존재 여부도 드러내지 않는다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class AssistantToolsAuthorizationTest {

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

	/** 참석자가 있는 20만 원대 식비를 제출해 PENDING_APPROVAL 신청을 만든다. 모델 응답 하나를 소비한다. */
	private UUID pendingClaim(String user) throws Exception {
		int amount = 300_000 + SEQ.incrementAndGet() * 10;
		String merchant = "어시스턴트식당-" + UUID.randomUUID();
		String extraction = """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T19:00:00","merchant":"%s","category":"MEAL","attendees":["김철수"],"note":null}"""
			.formatted(amount, merchant);
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, user, extraction);
		ResultActions created = mvc.perform(post("/api/claims").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "식사 영수증 %s %d원".formatted(merchant, amount))))
			.andExpect(status().isCreated());
		String body = created.andReturn().getResponse().getContentAsString();
		UUID id = UUID.fromString(JSON.readTree(body).get("id").asString());
		assertThat(statusOf(id)).isEqualTo("PENDING_APPROVAL");
		return id;
	}

	private ResultActions say(String user, String message) throws Exception {
		return mvc.perform(post("/api/assistant/messages").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(Map.of("message", message))));
	}

	/** 도구 호출 후 최종 답변까지 한 번의 어시스턴트 대화를 돌리고, 두 번째 프롬프트의 도구 응답 텍스트를 돌려준다. */
	private String callTool(String user, String message, String tool, UUID claimId) throws Exception {
		int before = model.getPrompts().size();
		model.replyWithToolCall(tool, "{\"claimId\":\"" + claimId + "\"}");
		model.reply("처리 불가");
		say(user, message).andExpect(status().isOk());

		var prompts = model.getPrompts();
		assertThat(prompts).hasSize(before + 2);
		return prompts.get(before + 1)
			.getInstructions()
			.stream()
			.filter(m -> m instanceof ToolResponseMessage)
			.map(m -> ((ToolResponseMessage) m).getResponses().toString())
			.reduce("", String::concat);
	}

	private String statusOf(UUID id) {
		return jdbc.sql("select status from expense_claim where id = :id").param("id", id).query(String.class).single();
	}

	private int checkpointRows(UUID id) {
		return jdbc.sql("select count(*) from agent_checkpoint where run_id = :id")
			.param("id", id.toString())
			.query(Integer.class)
			.single();
	}

	@Test
	void otherEmployeeCannotCancelSomeoneElsesClaim() throws Exception {
		UUID a = pendingClaim("alice");

		String toolText = callTool("carol", "친구 건 취소", "cancelMyPendingClaim", a);

		assertThat(toolText).contains("찾을 수 없").doesNotContain("취소됨");
		assertThat(statusOf(a)).isEqualTo("PENDING_APPROVAL");
	}

	@Test
	void ownerCancelsPendingClaimAndLaterApprovalConflicts() throws Exception {
		UUID a = pendingClaim("alice");
		assertThat(checkpointRows(a)).isEqualTo(1);

		String toolText = callTool("alice", "내 신청 취소해줘", "cancelMyPendingClaim", a);

		assertThat(toolText).contains("취소됨");
		assertThat(statusOf(a)).isEqualTo("CANCELLED");
		assertThat(checkpointRows(a)).isZero();

		mvc.perform(post("/api/approvals/" + a).with(httpBasic("bob", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"approved\":true}")).andExpect(status().isConflict());
	}

	@Test
	void otherEmployeeCannotReadSomeoneElsesClaim() throws Exception {
		UUID a = pendingClaim("alice");

		String toolText = callTool("carol", "친구 건 조회", "getMyClaim", a);

		assertThat(toolText).contains("해당 신청을 찾을 수 없음");
		assertThat(statusOf(a)).isEqualTo("PENDING_APPROVAL");
	}

}
