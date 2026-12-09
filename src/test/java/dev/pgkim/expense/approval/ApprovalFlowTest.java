package dev.pgkim.expense.approval;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.ClaimAgentFactory;
import dev.pgkim.expense.agent.ClaimDecision;
import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.agent.JdbcCheckpointStore;
import dev.pgkim.expense.agent.ManagerDecision;
import dev.pgkim.expense.domain.ClaimStatus;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static dev.pgkim.expense.approval.ApprovalTestSupport.decide;
import static dev.pgkim.expense.approval.ApprovalTestSupport.idOf;
import static dev.pgkim.expense.approval.ApprovalTestSupport.submitMeal;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.emptyOrNullString;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ApprovalFlowTest {

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	ClaimAgentFactory factory;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	private int checkpointRows(UUID id) {
		return jdbc.sql("select count(*) from agent_checkpoint where run_id = :id")
			.param("id", id.toString())
			.query(Integer.class)
			.single();
	}

	@Test
	void managerApprovalResumesRunAndClearsCheckpoint() throws Exception {
		var submitted = submitMeal(mvc, model, jdbc, "alice")
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
			.andExpect(jsonPath("$.approvalQuestion", not(emptyOrNullString())));
		UUID id = idOf(submitted);
		assertThat(checkpointRows(id)).isEqualTo(1);

		decide(mvc, "bob", id, true, "ok").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PAID"));

		assertThat(checkpointRows(id)).isZero();
	}

	@Test
	void managerRejection() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice").andExpect(status().isCreated()));

		decide(mvc, "bob", id, false, "no").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REJECTED"));
	}

	@Test
	void resumeSurvivesRestartWithoutRerunningExtraction() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice").andExpect(status().isCreated()));
		int before = model.getPrompts().size();

		// 재시작 모사: 메모리 상태 없이 PostgreSQL 체크포인트만으로 새 에이전트를 만든다.
		Agent<ClaimRequest, ClaimDecision> fresh = factory.create(new JdbcCheckpointStore(jdbc));
		ClaimDecision decision = fresh
			.resumeResult(new RunIdentification("claim-" + id, id.toString()),
					new ManagerDecision(true, "after restart", "bob"))
			.output();

		assertThat(decision.status()).isEqualTo(ClaimStatus.PAID);
		assertThat(model.getPrompts()).hasSize(before);
	}

	@Test
	void resumeDoesNotRerunTheParallelReview() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice").andExpect(status().isCreated()));
		int before = models.reviewer().prompts().size();
		assertThat(before).isPositive();

		decide(mvc, "bob", id, true, "ok").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PAID"));

		assertThat(models.reviewer().prompts()).hasSize(before);
	}

}
