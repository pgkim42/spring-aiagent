package dev.pgkim.expense.approval;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.ClaimDecision;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.agent.ManagerDecision;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimStatus;
import dev.pgkim.expense.payment.FakeErpClient;
import dev.pgkim.expense.payment.PaymentCommand;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static dev.pgkim.expense.approval.ApprovalTestSupport.decide;
import static dev.pgkim.expense.approval.ApprovalTestSupport.idOf;
import static dev.pgkim.expense.approval.ApprovalTestSupport.submitMeal;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 관리자 결정이 실행에 전달되는 도중 실패했거나 멈춘 건의 재시도({@code POST /api/approvals/{id}/retry}).
 * 재시도는 저장된 결정만 쓰므로 반려한 건은 지급되지 않고, 승인한 건은 한 번만 지급된다. 프로세스가 죽은 상황은
 * {@code updated_at}을 과거로 돌려 흉내 낸다.
 */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ApprovalRetryTest {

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

	@MockitoSpyBean
	FakeErpClient erp;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	private ResultActions retry(String user, UUID id) throws Exception {
		return mvc.perform(post("/api/approvals/" + id + "/retry").with(httpBasic(user, "pass")));
	}

	private void makeStale(UUID id) {
		jdbc.sql("update expense_claim set updated_at = now() - interval '10 minutes' where id = ?").param(id).update();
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

	/** 승인했지만 ERP 장애로 지급 노드가 실패해 FAILED로 끝난 청구. */
	private UUID approvedButPaymentFailed() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice").andExpect(jsonPath("$.status").value("PENDING_APPROVAL")));
		doThrow(new IllegalStateException("erp down")).when(this.erp).requestPayment(any(PaymentCommand.class));
		decide(mvc, "bob", id, true, "ok").andExpect(status().is5xxServerError());
		reset(this.erp);
		assertThat(statusOf(id)).isEqualTo("FAILED");
		assertThat(paymentRows(id)).isZero();
		return id;
	}

	@Test
	void failedPaymentIsPaidOnceOnRetry() throws Exception {
		UUID id = approvedButPaymentFailed();

		retry("bob", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
		assertThat(paymentRows(id)).isEqualTo(1);
		assertThat(checkpointRows(id)).isZero();

		retry("bob", id).andExpect(status().isConflict());
		assertThat(paymentRows(id)).isEqualTo(1);
	}

	@Test
	void onlyTheDecidingManagerCanRetry() throws Exception {
		UUID id = approvedButPaymentFailed();

		retry("dave", id).andExpect(status().isNotFound());
		retry("alice", id).andExpect(status().isForbidden());
		assertThat(statusOf(id)).isEqualTo("FAILED");
		assertThat(paymentRows(id)).isZero();
	}

	/** 화면의 "멈춘 결정" 목록에서 이 청구를 찾는다. 없으면 null. */
	private JsonNode stuckEntry(String manager, UUID id) throws Exception {
		String body = mvc.perform(get("/api/approvals/stuck").with(httpBasic(manager, "pass")))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
		for (JsonNode node : JsonMapper.builder().build().readTree(body)) {
			if (node.get("id").asString().equals(id.toString())) {
				return node;
			}
		}
		return null;
	}

	@Test
	void stuckListShowsOnlyMyStuckDecisionsWithTheStoredChoice() throws Exception {
		UUID id = approvedButPaymentFailed();

		JsonNode entry = stuckEntry("bob", id);
		assertThat(entry).isNotNull();
		assertThat(entry.get("approved").asBoolean()).isTrue();
		assertThat(entry.get("status").asString()).isEqualTo("FAILED");
		assertThat(entry.get("claimantId").asString()).isEqualTo("alice");
		assertThat(stuckEntry("dave", id)).isNull();
		mvc.perform(get("/api/approvals/stuck").with(httpBasic("alice", "pass"))).andExpect(status().isForbidden());

		// 신청자 화면은 decidedBy를 보고 "팀장이 다시 시도할 건"이라고 안내한다.
		mvc.perform(get("/api/claims/" + id).with(httpBasic("alice", "pass")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.decidedBy").value("bob"));

		retry("bob", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
		assertThat(stuckEntry("bob", id)).isNull();
	}

	@Test
	void stuckRejectionEndsRejectedAndIsNeverPaid() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice"));
		// 결정을 기록한 직후, 실행에 전달하기 전에 프로세스가 죽은 상황.
		claims.markDeciding(id, "bob", false, "no");

		// 아직 처리 중일 수 있는 건은 가로채지 않는다.
		retry("bob", id).andExpect(status().isConflict());

		makeStale(id);
		retry("bob", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
		assertThat(paymentRows(id)).isZero();
		assertThat(checkpointRows(id)).isZero();
	}

	@Test
	void stuckApprovalIsPaid() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice"));
		claims.markDeciding(id, "bob", true, "ok");
		makeStale(id);

		retry("bob", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
		assertThat(paymentRows(id)).isEqualTo(1);
	}

	@Test
	void finishedRunWithoutRecordedOutcomeIsSettledWithoutPayingAgain() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice"));
		claims.markDeciding(id, "bob", true, "ok");
		// 재개가 지급까지 끝냈지만 결과를 기록하기 전에 프로세스가 죽은 상황. 끝난 실행은 체크포인트가 없다.
		ClaimDecision decision = agent
			.resumeResult(new RunIdentification("claim-" + id, id.toString()), new ManagerDecision(true, "ok", "bob"))
			.output();
		assertThat(decision.status()).isEqualTo(ClaimStatus.PAID);
		assertThat(checkpointRows(id)).isZero();
		makeStale(id);

		retry("bob", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
		assertThat(paymentRows(id)).isEqualTo(1);
	}

	@Test
	void paidRunWithLeftoverUnreadableCheckpointIsSettledWithoutReplay() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice"));
		claims.markDeciding(id, "bob", true, "ok");
		RunIdentification runId = new RunIdentification("claim-" + id, id.toString());
		assertThat(agent.resumeResult(runId, new ManagerDecision(true, "ok", "bob")).output().status())
			.isEqualTo(ClaimStatus.PAID);
		// V7이 보존한 기지급 레코드처럼 카드 승인 연결을 지우고, 현재 그래프가 읽을 수 없는 체크포인트를 남긴다.
		jdbc.sql("update expense_claim set card_transaction_id = null where id = ?").param(id).update();
		jdbc.sql("insert into agent_checkpoint (session_id, run_id, snapshot) values (?, ?, '{\"legacy\":true}'::jsonb)")
			.params(runId.sessionId(), runId.runId())
			.update();
		makeStale(id);

		retry("bob", id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"));
		assertThat(statusOf(id)).isEqualTo("PAID");
		assertThat(checkpointRows(id)).isZero();
		assertThat(paymentRows(id)).isEqualTo(1);

		retry("bob", id).andExpect(status().isConflict());
		assertThat(paymentRows(id)).isEqualTo(1);
		verify(this.erp).requestPayment(any(PaymentCommand.class));
	}

	@Test
	void decisionRecordedBeforeV6IsNotRetried() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice"));
		// V6 이전에 결정된 건은 승인/반려 값이 없다. 결정을 짐작해 이어 가지 않는다.
		jdbc.sql("""
				update expense_claim set status = 'FAILED', decided_by = 'bob', decision_approved = null
				where id = ?
				""").param(id).update();

		retry("bob", id).andExpect(status().isConflict());
		assertThat(statusOf(id)).isEqualTo("FAILED");
		assertThat(paymentRows(id)).isZero();
	}

}
