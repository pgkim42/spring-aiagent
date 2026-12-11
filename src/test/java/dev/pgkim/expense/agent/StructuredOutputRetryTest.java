package dev.pgkim.expense.agent;

import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.domain.CardTransaction;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 추출 모델의 응답 JSON이 깨졌을 때 같은 프롬프트로 한 번만 다시 받는지 확인한다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class StructuredOutputRetryTest {

	@Autowired
	TestModelConfiguration.ScriptedModels models;

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	MeterRegistry registry;

	ScriptedChatModel model;

	@BeforeEach
	void setUp() {
		model = models.reset();
	}

	@Test
	void truncatedReplyIsRequestedAgainOnce() throws Exception {
		double retriesBefore = retries();
		String extraction = extraction("잘린응답택시");
		model.reply(extraction.substring(0, extraction.length() / 2));
		model.reply(extraction);

		String runId = idOf(submit(extraction).andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID"))
			.andExpect(jsonPath("$.extracted.amount").value(9300)));

		assertThat(model.getPrompts()).hasSize(2);
		// 두 번째 요청은 깨진 응답을 대화에 넣지 않은 같은 프롬프트다.
		assertThat(model.getPrompts().get(1).getInstructions()).isEqualTo(model.getPrompts().get(0).getInstructions());
		assertThat(modelCalls(runId)).isEqualTo(2);
		assertThat(retries()).isEqualTo(retriesBefore + 1);
	}

	@Test
	void wellFormedReplyIsNotRequestedAgain() throws Exception {
		double retriesBefore = retries();
		String extraction = extraction("정상응답택시");
		// 변환기가 받아 주는 코드 블록 감싸기는 깨진 응답이 아니다.
		model.reply("```json\n" + extraction + "\n```");

		String runId = idOf(submit(extraction).andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PAID")));

		assertThat(model.getPrompts()).hasSize(1);
		assertThat(modelCalls(runId)).isEqualTo(1);
		assertThat(retries()).isEqualTo(retriesBefore);
	}

	@Test
	void replyBrokenTwiceFailsTheClaimWithoutAThirdRequest() throws Exception {
		String extraction = extraction("두번잘린택시");
		String truncated = extraction.substring(0, extraction.length() / 2);
		model.reply(truncated);
		model.reply(truncated);

		submit(extraction).andExpect(status().isBadGateway())
			.andExpect(jsonPath("$.type").value("/problems/model-failure"));

		assertThat(model.getPrompts()).hasSize(2);
	}

	private static String extraction(String merchantPrefix) {
		return """
				{"amount":9300,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(merchantPrefix + "-" + UUID.randomUUID());
	}

	private ResultActions submit(String extraction) throws Exception {
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);
		return mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "택시 영수증 9,300원")));
	}

	private static String idOf(ResultActions result) throws Exception {
		return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
	}

	private long modelCalls(String runId) {
		return jdbc.sql("select count(*) from agent_audit_event where run_id = ? and event_type = 'MODEL_CALLED'")
			.param(runId)
			.query(Long.class)
			.single();
	}

	private double retries() {
		Counter counter = registry.find("expense.agent.model.output.retries").tag("stage", "extract").counter();
		return counter == null ? 0 : counter.count();
	}

}
