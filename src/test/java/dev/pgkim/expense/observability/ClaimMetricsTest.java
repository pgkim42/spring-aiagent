package dev.pgkim.expense.observability;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.ClaimAgentFactory;
import dev.pgkim.expense.domain.CardTransaction;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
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
	JdbcClient jdbc;

	@Autowired
	MeterRegistry registry;

	@Autowired
	ClaimAgentFactory agentFactory;

	@Value("${app.llm.claim-token-budget}")
	long claimTokenBudget;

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
		String extraction = """
				{"amount":8700,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(merchant);
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "택시 영수증 %s 8,700원".formatted(merchant))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"));

		assertThat(paidCount()).isEqualTo(paidBefore + 1);
		assertThat(timerCount()).isEqualTo(timerBefore + 1);
	}

	@Test
	void claimRecordsItsTokensByStageAndThePromptVersionOnce() throws Exception {
		double extractPromptBefore = stageTokens("extract", "prompt");
		long claimSamplesBefore = claimTokenSamples();
		double exceededBefore = budgetExceeded();
		String merchant = "토큰택시-" + UUID.randomUUID();
		String extraction = """
				{"amount":8800,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(merchant);
		model.usage(1000, 100);
		model.replyWithToolCall("lookupMerchant", "{\"name\":\"" + merchant + "\"}");
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "택시 영수증 %s 8,800원".formatted(merchant))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"))
			.andExpect(jsonPath("$.extractPromptVersion").value(agentFactory.extractPromptVersion()));

		// 도구 호출 한 번과 최종 응답 한 번, 둘 다 추출 단계다.
		assertThat(stageTokens("extract", "prompt")).isEqualTo(extractPromptBefore + 2000);
		assertThat(claimTokenSamples()).isEqualTo(claimSamplesBefore + 1);
		assertThat(budgetExceeded()).isEqualTo(exceededBefore);
		assertThat(agentFactory.extractPromptVersion()).matches("[0-9a-f]{12}");
	}

	@Test
	void claimOverTheTokenBudgetRaisesTheAlarm() throws Exception {
		double exceededBefore = budgetExceeded();
		String merchant = "예산초과택시-" + UUID.randomUUID();
		String extraction = """
				{"amount":8900,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(merchant);
		// 호출 두 번의 합이 예산을 막 넘는다.
		model.usage((int) (claimTokenBudget / 2) + 1, 0);
		model.replyWithToolCall("lookupMerchant", "{\"name\":\"" + merchant + "\"}");
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);

		mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "택시 영수증 %s 8,900원".formatted(merchant))))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"));

		assertThat(budgetExceeded()).isEqualTo(exceededBefore + 1);
	}

	private double stageTokens(String stage, String type) {
		Counter counter = this.registry.find("expense.agent.model.tokens").tag("stage", stage).tag("type", type).counter();
		return counter == null ? 0 : counter.count();
	}

	private long claimTokenSamples() {
		DistributionSummary summary = this.registry.find("expense.claims.tokens").tag("type", "prompt").summary();
		return summary == null ? 0 : summary.count();
	}

	private double budgetExceeded() {
		Counter counter = this.registry.find("expense.claims.token.budget.exceeded").counter();
		return counter == null ? 0 : counter.count();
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
