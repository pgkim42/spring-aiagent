package dev.pgkim.expense.observability;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.jayway.jsonpath.JsonPath;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.domain.CardTransaction;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.beans.factory.annotation.Autowired;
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
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class AuditTrailTest {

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
	void recordsNodeToolAndModelEventsForTheRun() throws Exception {
		String merchant = "감사택시-" + UUID.randomUUID();
		model.usage(120, 30);
		model.replyWithToolCall("lookupMerchant", "{\"name\":\"" + merchant + "\"}");
		String extraction = """
				{"amount":9100,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(merchant);
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);

		String content = mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "택시 영수증 %s 9,100원".formatted(merchant))))
			.andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString();
		String runId = JsonPath.read(content, "$.id");

		assertThat(count(runId, "NODE_COMPLETED", "evaluate")).isEqualTo(1);
		assertThat(count(runId, "TOOL_CALLED", "lookupMerchant")).isEqualTo(1);
		assertThat(this.jdbc
			.sql("""
					SELECT count(*) FROM agent_audit_event
					WHERE run_id = :runId AND event_type = 'MODEL_CALLED'
					  AND prompt_tokens = 120 AND completion_tokens = 30""")
			.param("runId", runId)
			.query(Long.class)
			.single()).isGreaterThanOrEqualTo(1);
	}

	private long count(String runId, String type, String name) {
		return this.jdbc
			.sql("SELECT count(*) FROM agent_audit_event WHERE run_id = :runId AND event_type = :type AND name = :name")
			.param("runId", runId)
			.param("type", type)
			.param("name", name)
			.query(Long.class)
			.single();
	}

}
