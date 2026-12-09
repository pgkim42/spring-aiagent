package dev.pgkim.expense.claim;

import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.ClaimDecision;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.RunIdentification;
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
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 관리자 결정 전에 실패했거나 멈춘 신청의 재시도({@code POST /api/claims/{id}/retry}). 프로세스가 죽은 상황은
 * {@code updated_at}을 과거로 돌려 흉내 낸다. 시간이 흐르기를 기다리지 않는다.
 */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ClaimRetryTest {

	private static final AtomicInteger SEQ = new AtomicInteger();

	private static final LocalDate REFERENCE_DATE = LocalDate.of(2026, 12, 5);

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ClaimRepository claims;

	@Autowired
	Agent<ClaimRequest, ClaimDecision> agent;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	private static String taxiReply(int amount, String merchant) {
		return """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T09:00:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(amount, merchant);
	}

	/** 처리 중에 프로세스가 죽은 것처럼 RECEIVED 청구를 하나 만든다. 카드 승인 건은 {@link #taxiReply}와 같은 값이다. */
	private UUID insertReceived(String merchant, int amount) {
		UUID id = UUID.randomUUID();
		CardTransaction card = TestCards.matching(jdbc, "alice", taxiReply(amount, merchant));
		claims.insert("claim-" + id,
				new ClaimRequest(id, card, "택시 영수증 " + merchant + " " + amount + "원", null, REFERENCE_DATE));
		return id;
	}

	/** 모델이 {@link #taxiReply}로 읽을 영수증을, 같은 값의 카드 승인 건으로 신청한다. */
	private ResultActions submitTaxi(int amount, String merchant, String receipt) throws Exception {
		CardTransaction card = TestCards.matching(jdbc, "alice", taxiReply(amount, merchant));
		return mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, receipt)));
	}

	private void makeStale(UUID id) {
		jdbc.sql("update expense_claim set updated_at = now() - interval '10 minutes' where id = ?").param(id).update();
	}

	private ResultActions retry(String user, UUID id) throws Exception {
		return mvc.perform(post("/api/claims/" + id + "/retry").with(httpBasic(user, "pass")));
	}

	private String statusOf(UUID id) {
		return jdbc.sql("select status from expense_claim where id = ?").param(id).query(String.class).single();
	}

	private int paymentRows(UUID id) {
		return jdbc.sql("select count(*) from payment_request where claim_id = ?").param(id).query(Integer.class).single();
	}

	private int checkpointRows(UUID id) {
		return jdbc.sql("select count(*) from agent_checkpoint where run_id = ?")
			.param(id.toString())
			.query(Integer.class)
			.single();
	}

	@Test
	void claimFailedByModelErrorRunsAgainOnRetry() throws Exception {
		int amount = 15_000 + SEQ.incrementAndGet() * 10;
		String receipt = "택시 영수증 재시도택시 " + amount + "원";
		model.failure("boom");
		submitTaxi(amount, "재시도택시", receipt).andExpect(status().isBadGateway());
		UUID id = jdbc.sql("select id from expense_claim where receipt_text = ?")
			.param(receipt)
			.query(UUID.class)
			.single();
		assertThat(statusOf(id)).isEqualTo("FAILED");

		model.reply(taxiReply(amount, "재시도택시"));
		retry("alice", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
		assertThat(paymentRows(id)).isEqualTo(1);
		assertThat(checkpointRows(id)).isZero();
	}

	@Test
	void receivedClaimIsRetriedOnlyAfterItIsStale() throws Exception {
		int amount = 16_000 + SEQ.incrementAndGet() * 10;
		UUID id = insertReceived("멈춤택시", amount);

		// 방금 접수된 건은 아직 처리 중일 수 있으므로 가로채지 않는다.
		retry("alice", id).andExpect(status().isConflict());
		assertThat(model.getPrompts()).isEmpty();

		makeStale(id);
		model.reply(taxiReply(amount, "멈춤택시"));
		retry("alice", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
		assertThat(paymentRows(id)).isEqualTo(1);
	}

	@Test
	void paidRunWithoutRecordedOutcomeIsSettledWithoutRunningAgain() throws Exception {
		int amount = 17_000 + SEQ.incrementAndGet() * 10;
		UUID id = insertReceived("기록누락택시", amount);
		model.reply(taxiReply(amount, "기록누락택시"));
		// 실행은 지급까지 끝났지만 결과를 기록하기 전에 연결이 끊겨 FAILED로 남은 상황.
		ClaimDecision decision = agent
			.result(new ClaimRequest(id, claims.findById(id).orElseThrow().card(), "택시 영수증 기록누락택시 " + amount + "원",
					null, REFERENCE_DATE),
					new RunIdentification("claim-" + id, id.toString()))
			.output();
		assertThat(decision.status()).isEqualTo(ClaimStatus.PAID);
		claims.markCancelled(id);
		assertThat(statusOf(id)).isEqualTo("FAILED");
		int promptsBefore = model.getPrompts().size();

		retry("alice", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));

		// 다시 추출하지 않고(모델 호출 없음) 지급 기록으로 상태만 맞춘다. 지급은 한 번뿐이다.
		assertThat(model.getPrompts()).hasSize(promptsBefore);
		assertThat(paymentRows(id)).isEqualTo(1);
	}

	@Test
	void othersClaimIsNotFoundAndFinishedClaimIsConflict() throws Exception {
		int amount = 18_000 + SEQ.incrementAndGet() * 10;
		UUID stuck = insertReceived("남의택시", amount);
		makeStale(stuck);
		retry("carol", stuck).andExpect(status().isNotFound());
		assertThat(statusOf(stuck)).isEqualTo("RECEIVED");

		int paidAmount = 19_000 + SEQ.incrementAndGet() * 10;
		model.reply(taxiReply(paidAmount, "끝난택시"));
		String body = submitTaxi(paidAmount, "끝난택시", "택시 영수증 끝난택시 %d원".formatted(paidAmount))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		UUID paid = UUID.fromString(JSON.readTree(body).get("id").asString());
		retry("alice", paid).andExpect(status().isConflict());
		assertThat(paymentRows(paid)).isEqualTo(1);
	}

	@Test
	void claimWithManagerDecisionIsNotRetriedByClaimant() throws Exception {
		int amount = 20_000 + SEQ.incrementAndGet() * 10;
		UUID id = insertReceived("결정된택시", amount);
		jdbc.sql("""
				update expense_claim set status = 'FAILED', decided_by = 'bob', decision_approved = false
				where id = ?
				""").param(id).update();

		// 결정이 기록된 건은 결정을 바꿀 수 없도록 관리자 재시도로만 이어 간다.
		retry("alice", id).andExpect(status().isConflict());
		assertThat(statusOf(id)).isEqualTo("FAILED");
		assertThat(model.getPrompts()).isEmpty();
	}

}
