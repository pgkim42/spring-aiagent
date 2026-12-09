package dev.pgkim.expense.approval;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;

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
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ApprovalAuthorizationTest {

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

	private UUID pending(String user) throws Exception {
		return idOf(submitMeal(mvc, model, jdbc, user).andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PENDING_APPROVAL")));
	}

	@Test
	void notTheClaimantsManagerGetsNotFound() throws Exception {
		UUID id = pending("alice");

		decide(mvc, "dave", id, true, "x").andExpect(status().isNotFound());
	}

	@Test
	void employeeRoleIsForbidden() throws Exception {
		UUID id = pending("alice");

		decide(mvc, "carol", id, true, "x").andExpect(status().isForbidden());
	}

	@Test
	void selfApprovalIsForbidden() throws Exception {
		UUID id = pending("bob");

		decide(mvc, "bob", id, true, "x").andExpect(status().isForbidden());
	}

	@Test
	void unknownClaimIsNotFound() throws Exception {
		decide(mvc, "bob", UUID.randomUUID(), true, "x").andExpect(status().isNotFound());
	}

	@Test
	void listsOnlyDirectReportsPendingClaimsAndSkipperCanApproveManagersClaim() throws Exception {
		UUID aliceClaim = pending("alice");
		UUID bobClaim = pending("bob");

		mvc.perform(get("/api/approvals").with(httpBasic("dave", "pass")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[*].id", hasItem(bobClaim.toString())))
			.andExpect(jsonPath("$[*].id", not(hasItem(aliceClaim.toString()))));

		mvc.perform(get("/api/approvals").with(httpBasic("bob", "pass")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[*].id", hasItem(aliceClaim.toString())))
			.andExpect(jsonPath("$[*].id", not(hasItem(bobClaim.toString()))));

		decide(mvc, "dave", bobClaim, true, "ok").andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PAID"));
	}

}
