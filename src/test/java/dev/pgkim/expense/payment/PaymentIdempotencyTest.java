package dev.pgkim.expense.payment;

import java.time.LocalDate;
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
import dev.pgkim.expense.agent.ClaimAgentFactory;
import dev.pgkim.expense.agent.ClaimDecision;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.agent.JdbcCheckpointStore;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentInterceptor;
import org.springframework.ai.agent.RunException;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.graph.NodeInterceptor;
import org.springframework.ai.agent.test.ScriptedChatModel;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 결제 부작용의 멱등성: 결제 직후·체크포인트 직전 크래시를 주입해도 결제는 한 번만 일어난다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class PaymentIdempotencyTest {

	private static final AtomicInteger SEQ = new AtomicInteger();

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ClaimAgentFactory factory;

	@Autowired
	JdbcCheckpointStore checkpointStore;

	@Autowired
	ClaimRepository claimRepository;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	private int paymentRows(UUID claimId) {
		return jdbc.sql("select count(*) from payment_request where claim_id = :id")
			.param("id", claimId)
			.query(Integer.class)
			.single();
	}

	private int checkpointRows(UUID claimId) {
		return jdbc.sql("select count(*) from agent_checkpoint where run_id = :id")
			.param("id", claimId.toString())
			.query(Integer.class)
			.single();
	}

	private static String taxiJson(int amount, String merchant) {
		return """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T09:00:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(amount, merchant);
	}

	@Test
	void crashAfterPaymentBeforeCheckpointDoesNotPayTwice() {
		UUID id = UUID.randomUUID();
		String merchant = "결제크래시택시-" + UUID.randomUUID();
		String receipt = "택시 영수증 " + merchant + " 15,500원";
		LocalDate referenceDate = LocalDate.of(2026, 12, 5);
		String extraction = taxiJson(15_500, merchant);
		ClaimRequest request = new ClaimRequest(id, TestCards.matching(jdbc, "alice", extraction), receipt, null,
				referenceDate);
		claimRepository.insert("claim-" + id, request);
		model.reply(extraction);

		AtomicInteger payExecutions = new AtomicInteger();
		NodeInterceptor crashOnFirstPay = (jp, node, input, ctx) -> {
			if (!"pay".equals(node.getName())) {
				return jp.proceed(node, input, ctx);
			}
			int run = payExecutions.incrementAndGet();
			Object output = jp.proceed(node, input, ctx);
			if (run == 1) {
				throw new IllegalStateException("simulated crash after pay");
			}
			return output;
		};
		// CheckpointFeature보다 안쪽에 설치되므로, 예외는 pay 체크포인트가 저장되기 전에 난다.
		Agent<ClaimRequest, ClaimDecision> agent = factory.create(checkpointStore,
				List.<AgentInterceptor<?>>of(crashOnFirstPay));
		RunIdentification runId = new RunIdentification("claim-" + id, id.toString());

		assertThatThrownBy(() -> agent.result(request, runId)).isInstanceOf(RunException.class)
			.hasRootCauseInstanceOf(IllegalStateException.class)
			.hasStackTraceContaining("simulated crash after pay");

		assertThat(paymentRows(id)).isEqualTo(1);
		assertThat(checkpointRows(id)).isEqualTo(1);
		int promptsBefore = model.getPrompts().size();

		ClaimDecision decision = agent.result(request, runId).output();

		assertThat(decision.status()).isEqualTo(ClaimStatus.PAID);
		assertThat(decision.paymentId()).isNotNull();
		assertThat(paymentRows(id)).isEqualTo(1);
		assertThat(payExecutions.get()).isEqualTo(2);
		assertThat(model.getPrompts()).hasSize(promptsBefore);
		assertThat(checkpointRows(id)).isZero();
	}

	@Test
	void doubleApprovalPaysOnlyOnce() throws Exception {
		int amount = 300_000 + SEQ.incrementAndGet() * 10;
		String merchant = "결제이중승인식당-" + UUID.randomUUID();
		String extraction = """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T19:00:00","merchant":"%s","category":"MEAL","attendees":["김철수"],"note":null}"""
			.formatted(amount, merchant);
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);
		ResultActions submitted = mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "식사 영수증 %s %d원".formatted(merchant, amount))));
		submitted.andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
		UUID id = UUID.fromString(
				JSON.readTree(submitted.andReturn().getResponse().getContentAsString()).get("id").asString());

		approve(id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
		approve(id).andExpect(status().isConflict());

		assertThat(paymentRows(id)).isEqualTo(1);
	}

	@Test
	void autoApprovedSubmitIsPaid() throws Exception {
		String merchant = "결제자동승인택시-" + UUID.randomUUID();
		String extraction = taxiJson(14_200, merchant);
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "택시 영수증 %s 14,200원".formatted(merchant))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"));
	}

	private ResultActions approve(UUID id) throws Exception {
		return mvc.perform(post("/api/approvals/" + id).with(httpBasic("bob", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"approved":true,"comment":"ok"}"""));
	}

}
