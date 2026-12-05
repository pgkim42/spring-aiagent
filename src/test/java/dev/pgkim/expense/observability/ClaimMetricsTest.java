package dev.pgkim.expense.observability;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class ClaimMetricsTest {

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	MockMvc mvc;

	@Autowired
	MeterRegistry registry;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	@Test
	void autoApprovedClaimIncrementsPaidCounterAndDurationTimerOnce() throws Exception {
		double paidBefore = paidCount();
		long timerBefore = timerCount();
		String merchant = "지표택시-" + UUID.randomUUID();
		model.reply("""
				{"amount":8700,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(merchant));

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"receiptText":"택시 영수증 %s 8,700원"}""".formatted(merchant)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"));

		assertThat(paidCount()).isEqualTo(paidBefore + 1);
		assertThat(timerCount()).isEqualTo(timerBefore + 1);
	}

	private double paidCount() {
		Counter counter = this.registry.find("expense.claims.decided").tag("outcome", "PAID").counter();
		return counter == null ? 0 : counter.count();
	}

	private long timerCount() {
		Timer timer = this.registry.find("expense.claims.agent.duration").timer();
		return timer == null ? 0 : timer.count();
	}

}
