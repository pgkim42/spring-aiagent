package dev.pgkim.expense.approval;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.payment.FakeErpClient;
import dev.pgkim.expense.payment.PaymentCommand;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;

import static dev.pgkim.expense.approval.ApprovalTestSupport.decide;
import static dev.pgkim.expense.approval.ApprovalTestSupport.idOf;
import static dev.pgkim.expense.approval.ApprovalTestSupport.submitMeal;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 재개 중 결제가 실패한 승인: 청구는 FAILED로 끝나고, 이후 결정은 조용히 무시되지 않고 409로 거절된다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ApprovalFailureTest {

	private static final String RAW_CARD = "4111-1111-1111-1111";

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@MockitoSpyBean
	FakeErpClient erp;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	private String statusOf(UUID id) {
		return jdbc.sql("select status from expense_claim where id = :id").param("id", id).query(String.class).single();
	}

	private int paymentRows(UUID id) {
		return jdbc.sql("select count(*) from payment_request where claim_id = :id")
			.param("id", id)
			.query(Integer.class)
			.single();
	}

	private int checkpointsContaining(String text) {
		return jdbc.sql("select count(*) from agent_checkpoint where snapshot::text like :pattern")
			.param("pattern", "%" + text + "%")
			.query(Integer.class)
			.single();
	}

	@Test
	void failedPaymentEndsAsFailedAndLaterRejectionIsConflict() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice").andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL")));
		doThrow(new IllegalStateException("erp down")).when(this.erp).requestPayment(any(PaymentCommand.class));

		decide(mvc, "bob", id, true, "ok " + RAW_CARD).andExpect(status().is5xxServerError());

		assertThat(statusOf(id)).isEqualTo("FAILED");
		assertThat(paymentRows(id)).isZero();

		decide(mvc, "bob", id, false, "no").andExpect(status().isConflict());

		assertThat(statusOf(id)).isEqualTo("FAILED");
		assertThat(paymentRows(id)).isZero();
		// 실패한 재개 뒤에도 남아 있는 체크포인트와 청구 행 어디에도 카드 원문이 없다.
		assertThat(checkpointsContaining(RAW_CARD)).isZero();
		assertThat(jdbc.sql("select decision_comment from expense_claim where id = :id")
			.param("id", id)
			.query(String.class)
			.single()).doesNotContain(RAW_CARD);
	}

	@Test
	void managerCommentIsMaskedBeforeItIsStored() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice").andExpect(status().isCreated()));

		decide(mvc, "bob", id, true, "승인 " + RAW_CARD).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PAID"));

		String comment = jdbc.sql("select decision_comment from expense_claim where id = :id")
			.param("id", id)
			.query(String.class)
			.single();
		assertThat(comment).contains("****-****-****-1111").doesNotContain(RAW_CARD);
		assertThat(checkpointsContaining(RAW_CARD)).isZero();
	}

}
