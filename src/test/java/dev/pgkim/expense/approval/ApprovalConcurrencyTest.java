package dev.pgkim.expense.approval;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ApprovalConcurrencyTest {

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

	@Test
	void simultaneousApprovalsYieldExactlyOneSuccessAndOneConflict() throws Exception {
		UUID id = idOf(submitMeal(mvc, model, jdbc, "alice").andExpect(status().isCreated()));

		CountDownLatch start = new CountDownLatch(1);
		ExecutorService pool = Executors.newFixedThreadPool(2);
		try {
			Callable<Integer> approve = () -> {
				start.await();
				return decide(mvc, "bob", id, true, "ok").andReturn().getResponse().getStatus();
			};
			Future<Integer> first = pool.submit(approve);
			Future<Integer> second = pool.submit(approve);
			start.countDown();

			List<Integer> statuses = new ArrayList<>();
			statuses.add(first.get(30, TimeUnit.SECONDS));
			statuses.add(second.get(30, TimeUnit.SECONDS));
			assertThat(statuses).containsExactlyInAnyOrder(200, 409);
		}
		finally {
			pool.shutdownNow();
		}

		mvc.perform(get("/api/claims/" + id).with(httpBasic("alice", "pass")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("PAID"));
	}

}
