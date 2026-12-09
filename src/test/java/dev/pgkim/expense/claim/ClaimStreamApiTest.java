package dev.pgkim.expense.claim;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ClaimRepository;

import org.springframework.ai.agent.test.ScriptedChatModel;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ClaimStreamApiTest {

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ClaimRepository claims;

	@Autowired
	ClaimService service;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	private String stream(CardTransaction card, String receiptText) throws Exception {
		MvcResult started = mvc.perform(post("/api/claims/stream").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.accept(MediaType.TEXT_EVENT_STREAM)
			.content(TestCards.claimBody(card, receiptText)))
			.andExpect(request().asyncStarted())
			.andReturn();
		return mvc.perform(asyncDispatch(started)).andReturn().getResponse().getContentAsString();
	}

	private String statusOf(String receiptText) {
		return jdbc.sql("select status from expense_claim where receipt_text = :text")
			.param("text", receiptText)
			.query(String.class)
			.single();
	}

	@Test
	void autoApprovedClaimStreamsNodesThenResult() throws Exception {
		String extraction = """
				{"amount":12700,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"스트림택시","category":"TAXI","attendees":[],"note":null}""";
		model.reply(extraction);
		String receipt = "택시 영수증 stream-taxi 12,700원";

		String body = stream(TestCards.matching(jdbc, "alice", extraction), receipt);

		assertThat(body).contains("event:node");
		assertThat(body).contains("event:result");
		assertThat(body.indexOf("event:node")).isLessThan(body.indexOf("event:result"));
		assertThat(body.substring(body.indexOf("event:result"))).contains("\"status\":\"PAID\"");
		assertThat(statusOf(receipt)).isEqualTo("PAID");
	}

	@Test
	void claimNeedingApprovalEndsWithInterrupted() throws Exception {
		String extraction = """
				{"amount":83300,"currency":"KRW","spentAt":"2026-12-04T12:30:00","merchant":"스트림식당","category":"MEAL","attendees":["김철수"],"note":null}""";
		model.reply(extraction);
		String receipt = "식사 영수증 stream-meal 83,300원";

		String body = stream(TestCards.matching(jdbc, "alice", extraction), receipt);

		assertThat(body).contains("event:interrupted");
		assertThat(body).doesNotContain("event:result");
		assertThat(body.substring(body.indexOf("event:interrupted"))).contains("PENDING_APPROVAL");
		assertThat(body.lastIndexOf("event:")).isEqualTo(body.indexOf("event:interrupted"));
		assertThat(statusOf(receipt)).isEqualTo("PENDING_APPROVAL");
	}

	@Test
	void modelFailureStreamsErrorEvent() throws Exception {
		model.failure("boom");
		String receipt = "영수증 stream-failure 12,900원";

		String body = stream(TestCards.issue(jdbc, "alice"), receipt);

		assertThat(body).contains("event:error");
		assertThat(body).contains("/problems/model-failure");
		assertThat(statusOf(receipt)).isEqualTo("FAILED");
	}

	@Test
	void clientCancelMarksReceivedClaimFailed() {
		ClaimRequest request = TestCards.claimRequest(jdbc, "alice", "영수증 stream-cancel 13,100원");
		UUID id = request.claimId();
		claims.insert("claim-" + id, request);

		service.cancelledByClient(id);

		var row = claims.findById(id).orElseThrow();
		assertThat(row.status().name()).isEqualTo("FAILED");
		assertThat(row.decisionComment()).isEqualTo("cancelled by client");
	}

}
