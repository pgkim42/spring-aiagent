package dev.pgkim.expense.claim;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.domain.CardTransaction;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ClaimApiTest {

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

	/** 모델이 읽을 값을 스크립트하고, 같은 값의 alice 카드 승인 건을 돌려준다. */
	private CardTransaction scripted(String extraction) {
		model.reply(extraction);
		return TestCards.matching(jdbc, "alice", extraction);
	}

	private MvcResult submit(String user, CardTransaction card, String receiptText) throws Exception {
		return mvc.perform(post("/api/claims").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, receiptText))).andReturn();
	}

	@Test
	void taxiIsAutoApproved() throws Exception {
		CardTransaction card = scripted("""
				{"amount":12100,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"카카오T 자동승인","category":"TAXI","attendees":[],"note":null}""");

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "택시 영수증 taxi-auto-approve 12,000원")))
			.andExpect(status().isCreated())
			.andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("/api/claims/")))
			.andExpect(jsonPath("$.status").value("PAID"))
			.andExpect(jsonPath("$.verdict").value("AUTO_APPROVE"))
			.andExpect(jsonPath("$.extracted.category").value("TAXI"));
	}

	@Test
	void expensiveMealNeedsApproval() throws Exception {
		CardTransaction card = scripted("""
				{"amount":80100,"currency":"KRW","spentAt":"2026-12-04T12:30:00","merchant":"한식당 한도초과","category":"MEAL","attendees":["김철수"],"note":null}""");

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "식사 영수증 meal-over-limit 80,000원")))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
			.andExpect(jsonPath("$.verdict").value("NEEDS_APPROVAL"))
			.andExpect(jsonPath("$.reasons[0].code").value("OVER_LIMIT"));
	}

	@Test
	void mealWithoutAttendeesNeedsInfo() throws Exception {
		CardTransaction card = scripted("""
				{"amount":30100,"currency":"KRW","spentAt":"2026-12-04T12:30:00","merchant":"한식당 참석자누락","category":"MEAL","attendees":[],"note":null}""");

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "식사 영수증 meal-no-attendees 30,000원")))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("NEEDS_INFO"))
			.andExpect(jsonPath("$.verdict").value("NEEDS_INFO"))
			.andExpect(jsonPath("$.reasons[0].code").value("MISSING_ATTENDEES"));
	}

	@Test
	void modelFailureIsSavedAsFailedAndReturnsBadGateway() throws Exception {
		model.failure("boom");
		String receipt = "영수증 model-failure 12,000원";

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(TestCards.issue(jdbc, "alice"), receipt)))
			.andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.type").value("/problems/model-failure"));

		List<String> statuses = jdbc.sql("select status from expense_claim where receipt_text = :text")
			.param("text", receipt)
			.query(String.class)
			.list();
		assertThat(statuses).containsExactly("FAILED");
	}

	@Test
	void unauthenticatedIsUnauthorized() throws Exception {
		mvc.perform(post("/api/claims").contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(TestCards.issue(jdbc, "alice"), "영수증 no-auth 12,000원")))
			.andExpect(status().isUnauthorized());
	}

	@Test
	void onlyClaimantAndTheirManagerCanRead() throws Exception {
		CardTransaction card = scripted("""
				{"amount":12200,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"카카오T 조회권한","category":"TAXI","attendees":[],"note":null}""");
		MvcResult created = submit("alice", card, "택시 영수증 visibility 12,000원");
		assertThat(created.getResponse().getStatus()).isEqualTo(201);
		String location = created.getResponse().getHeader("Location");
		assertThat(location).isNotNull();

		mvc.perform(get(location).with(httpBasic("alice", "pass"))).andExpect(status().isOk());
		mvc.perform(get(location).with(httpBasic("bob", "pass"))).andExpect(status().isOk());
		mvc.perform(get(location).with(httpBasic("carol", "pass"))).andExpect(status().isNotFound());
		mvc.perform(get(location).with(httpBasic("dave", "pass"))).andExpect(status().isNotFound());
	}

	@Test
	void listShowsOnlyMyOwnClaims() throws Exception {
		CardTransaction card = scripted("""
				{"amount":12300,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"카카오T 목록조회","category":"TAXI","attendees":[],"note":null}""");
		MvcResult created = submit("alice", card, "택시 영수증 my-list 12,300원");
		assertThat(created.getResponse().getStatus()).isEqualTo(201);
		String id = created.getResponse().getHeader("Location").substring("/api/claims/".length());

		mvc.perform(get("/api/claims").with(httpBasic("alice", "pass")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '%s')].merchant", id).value("카카오T 목록조회"))
			.andExpect(jsonPath("$[?(@.id == '%s')].status", id).value("PAID"));
		mvc.perform(get("/api/claims").with(httpBasic("carol", "pass")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[?(@.id == '%s')]", id).isEmpty());
	}

	@Test
	void missingClaimIsNotFound() throws Exception {
		mvc.perform(get("/api/claims/00000000-0000-0000-0000-000000000000").with(httpBasic("alice", "pass")))
			.andExpect(status().isNotFound());
	}

	@Test
	void blankReceiptTextIsBadRequest() throws Exception {
		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(TestCards.issue(jdbc, "alice"), "   "))).andExpect(status().isBadRequest());
	}

	@Test
	void promptCarriesReferenceDateAndReceiptText() throws Exception {
		CardTransaction card = scripted("""
				{"amount":12300,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"카카오T 프롬프트","category":"TAXI","attendees":[],"note":null}""");
		String receipt = "택시 영수증 prompt-check 12,000원";
		assertThat(submit("alice", card, receipt).getResponse().getStatus()).isEqualTo(201);

		List<Prompt> prompts = model.getPrompts();
		assertThat(prompts).isNotEmpty();
		String userText = prompts.get(prompts.size() - 1).getUserMessage().getText();
		assertThat(userText).contains("기준일: 2026-12-05").contains(receipt);
	}

}
