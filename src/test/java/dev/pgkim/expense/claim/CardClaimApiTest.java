package dev.pgkim.expense.claim;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.domain.CardTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.messages.Message;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 카드 승인 건 기반 신청: 지급 금액의 출처, 승인 건당 신청 하나, 모델과 카드 값의 분리. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class CardClaimApiTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private static final LocalDateTime WEEKDAY_MORNING = LocalDateTime.of(2026, 12, 4, 8, 10);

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

	private static String taxiReading(int amount, String merchant) {
		return """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(amount, merchant);
	}

	private static String mealReading(int amount, String merchant, String attendees) {
		return """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T12:10:00","merchant":"%s","category":"MEAL","attendees":%s,"note":null}"""
			.formatted(amount, merchant, attendees);
	}

	private ResultActions submit(String user, CardTransaction card, String receipt, String memo) throws Exception {
		return mvc.perform(post("/api/claims").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, receipt, memo)));
	}

	private static UUID idOf(ResultActions result) throws Exception {
		return UUID.fromString(JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("id").asString());
	}

	private BigDecimal paidAmount(UUID claimId) {
		return jdbc.sql("select amount from payment_request where claim_id = ?")
			.param(claimId)
			.query(BigDecimal.class)
			.single();
	}

	private int claimsFor(CardTransaction card) {
		return jdbc.sql("select count(*) from expense_claim where card_transaction_id = ?")
			.param(card.id())
			.query(Integer.class)
			.single();
	}

	@Test
	void receiptAmountDifferentFromCardNeedsApprovalAndPaysTheCardAmount() throws Exception {
		CardTransaction card = TestCards.issue(jdbc, "alice", new BigDecimal("12345"), "KRW", WEEKDAY_MORNING,
				"(주)카카오모빌리티");
		model.reply(taxiReading(21000, "카카오T"));

		ResultActions submitted = submit("alice", card, "카카오T 택시 2026-12-04 08:10 결제 21,000원", null)
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
			.andExpect(jsonPath("$.reasons[*].code").value(hasItem("RECEIPT_MISMATCH")))
			.andExpect(jsonPath("$.card.id").value(card.id().toString()))
			.andExpect(jsonPath("$.extracted.amount").value(21000));
		UUID id = idOf(submitted);

		mvc.perform(post("/api/approvals/" + id).with(httpBasic("bob", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"approved\":true,\"comment\":\"확인함\"}"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PAID"));

		assertThat(paidAmount(id)).isEqualByComparingTo("12345");
	}

	@Test
	void extractionModelNeverSeesCardValues() throws Exception {
		CardTransaction card = TestCards.issue(jdbc, "alice", new BigDecimal("13579"), "KRW", WEEKDAY_MORNING,
				"카드사등록상호");
		model.reply(taxiReading(24680, "카카오T"));

		submit("alice", card, "카카오T 택시 결제 24,680원", null).andExpect(status().isCreated());

		assertThat(model.getPrompts()).isNotEmpty();
		assertThat(model.getPrompts().stream().flatMap(p -> p.getInstructions().stream()).map(Message::getText))
			.noneMatch(t -> t != null && (t.contains("13579") || t.contains("13,579") || t.contains(card.approvalNo())
					|| t.contains("카드사등록상호")));
	}

	@Test
	void cardTransactionWithALiveClaimCannotBeClaimedAgain() throws Exception {
		String reading = taxiReading(12100, "한번만택시-" + UUID.randomUUID());
		CardTransaction card = TestCards.matching(jdbc, "alice", reading);
		model.reply(reading);
		submit("alice", card, "택시 영수증 12,100원", null).andExpect(jsonPath("$.status").value("PAID"));
		int promptsBefore = model.getPrompts().size();

		submit("alice", card, "같은 결제 다시 12,100원", null).andExpect(status().isConflict());

		assertThat(model.getPrompts()).hasSize(promptsBefore);
		assertThat(claimsFor(card)).isEqualTo(1);
		mvc.perform(get("/api/card-transactions").with(httpBasic("alice", "pass")))
			.andExpect(jsonPath("$[*].id").value(not(hasItem(card.id().toString()))));
	}

	@Test
	void needsInfoClaimLeavesTheCardTransactionClaimable() throws Exception {
		String merchant = "보완식당-" + UUID.randomUUID();
		CardTransaction card = TestCards.matching(jdbc, "alice", mealReading(23000, merchant, "[]"));
		model.reply(mealReading(23000, merchant, "[]"));
		submit("alice", card, "점심 23,000원", null).andExpect(jsonPath("$.status").value("NEEDS_INFO"));
		mvc.perform(get("/api/card-transactions").with(httpBasic("alice", "pass")))
			.andExpect(jsonPath("$[*].id").value(hasItem(card.id().toString())));

		model.reply(mealReading(23000, merchant, "[\"김철수\"]"));
		submit("alice", card, "점심 23,000원", "참석: 김철수").andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"));

		assertThat(claimsFor(card)).isEqualTo(2);
	}

	@Test
	void recentClaimsToolHidesTheCurrentCardApprovalButKeepsOtherHistory() throws Exception {
		String otherMerchant = "무관식당-" + UUID.randomUUID();
		String otherReading = mealReading(31000, otherMerchant, "[\"이영희\"]");
		model.reply(otherReading);
		UUID otherId = idOf(submit("alice", TestCards.matching(jdbc, "alice", otherReading), "무관 점심 31,000원", null)
			.andExpect(status().isCreated()));

		String merchant = "비공개카드식당-" + UUID.randomUUID();
		CardTransaction card = TestCards.matching(jdbc, "alice", mealReading(23456, merchant, "[]"));
		model.reply(mealReading(23456, merchant, "[]"));
		UUID needsInfoId = idOf(submit("alice", card, "점심 23,456원", null)
			.andExpect(jsonPath("$.status").value("NEEDS_INFO")));

		model = models.reset();
		model.replyWithToolCall("findMyRecentClaims", "{\"days\":30}");
		model.reply(mealReading(23456, merchant, "[\"김철수\"]"));
		submit("alice", card, "점심 23,456원", "참석: 김철수").andExpect(status().isCreated());

		assertThat(model.getPrompts()).hasSize(2);
		String toolText = model.getPrompts().get(1).getInstructions().stream()
			.filter(m -> m instanceof ToolResponseMessage)
			.flatMap(m -> ((ToolResponseMessage) m).getResponses().stream())
			.map(ToolResponseMessage.ToolResponse::responseData)
			.reduce("", String::concat);
		assertThat(toolText).contains(otherId.toString().substring(0, 8)).contains(otherMerchant).contains("31000");
		assertThat(toolText).doesNotContain(merchant)
			.doesNotContain("23456")
			.doesNotContain(needsInfoId.toString().substring(0, 8));
	}

	@Test
	void anotherEmployeesCardTransactionIsNotFound() throws Exception {
		CardTransaction alices = TestCards.issue(jdbc, "alice");

		submit("carol", alices, "남의 카드 영수증", null).andExpect(status().isNotFound());

		assertThat(claimsFor(alices)).isZero();
		assertThat(model.getPrompts()).isEmpty();
	}

	@Test
	void claimWithoutCardTransactionIsBadRequest() throws Exception {
		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("{\"receiptText\":\"카드 없이 올린 영수증 29,000원\"}")).andExpect(status().isBadRequest());

		assertThat(model.getPrompts()).isEmpty();
	}

}
