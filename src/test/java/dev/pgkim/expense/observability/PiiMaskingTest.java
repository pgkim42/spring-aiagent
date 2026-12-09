package dev.pgkim.expense.observability;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.domain.CardTransaction;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 카드번호가 프롬프트·청구 행·체크포인트·감사 기록 어디에도 원문으로 남지 않는지 세 경로(승인 대기·자동 승인·SSE)로 본다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class PiiMaskingTest {

	private static final String RAW_CARD = "1234-5678-9012-3456";

	private static final String MASKED_CARD = "****-****-****-3456";

	private static final AtomicInteger SEQ = new AtomicInteger();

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
	void pendingApprovalClaimKeepsNoRawCardAnywhere() throws Exception {
		// 표식에 숫자를 넣지 않는다. 무작위 UUID의 숫자가 카드번호처럼 이어지면 마스킹되어 행을 찾을 수 없게 된다.
		String marker = "pii-meal-marker";
		int amount = 300_000 + SEQ.incrementAndGet() * 10;
		String extraction = """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T19:00:00","merchant":"%s","category":"MEAL","attendees":["김철수"],"note":null}"""
			.formatted(amount, marker);
		model.reply(extraction);

		MvcResult result = mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(extraction, marker, amount)))
			.andExpect(status().isCreated())
			.andReturn();
		assertThat(result.getResponse().getContentAsString()).contains("PENDING_APPROVAL");

		assertNoRawCard(marker, true);
	}

	@Test
	void autoApprovedClaimKeepsNoRawCardAnywhere() throws Exception {
		String marker = "pii-taxi-marker";
		int amount = 10_000 + SEQ.incrementAndGet() * 10;
		String extraction = taxiReply(marker, amount);
		model.reply(extraction);

		MvcResult result = mvc.perform(post("/api/claims").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(body(extraction, marker, amount)))
			.andExpect(status().isCreated())
			.andReturn();
		assertThat(result.getResponse().getContentAsString()).contains("PAID");

		assertNoRawCard(marker, false);
	}

	@Test
	void streamedClaimKeepsNoRawCardAnywhere() throws Exception {
		String marker = "pii-stream-marker";
		int amount = 10_000 + SEQ.incrementAndGet() * 10;
		String extraction = taxiReply(marker, amount);
		model.reply(extraction);

		MvcResult started = mvc.perform(post("/api/claims/stream").with(httpBasic("alice", "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.accept(MediaType.TEXT_EVENT_STREAM)
			.content(body(extraction, marker, amount)))
			.andExpect(request().asyncStarted())
			.andReturn();
		mvc.perform(asyncDispatch(started)).andExpect(status().isOk());

		assertNoRawCard(marker, false);
	}

	private static String taxiReply(String merchant, int amount) {
		return """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T08:10:00","merchant":"%s","category":"TAXI","attendees":[],"note":null}"""
			.formatted(amount, merchant);
	}

	/** 모델이 {@code extraction}으로 읽을, 카드번호가 섞인 영수증과 메모를 같은 값의 카드 승인 건으로 신청하는 본문. */
	private String body(String extraction, String marker, int amount) {
		CardTransaction card = TestCards.matching(jdbc, "alice", extraction);
		return TestCards.claimBody(card, "영수증 %s %d원 카드 %s".formatted(marker, amount, RAW_CARD),
				"메모 %s 카드 %s".formatted(marker, RAW_CARD));
	}

	private void assertNoRawCard(String marker, boolean checkpointExpected) {
		// 모델로 나간 프롬프트
		List<Prompt> prompts = model.getPrompts();
		assertThat(prompts).isNotEmpty();
		List<String> texts = prompts.stream()
			.flatMap(p -> p.getInstructions().stream())
			.map(Message::getText)
			.filter(t -> t != null)
			.toList();
		assertThat(texts).noneMatch(t -> t.contains(RAW_CARD)).anyMatch(t -> t.contains(MASKED_CARD));

		// 청구 행
		var claim = jdbc.sql("select id, receipt_text, memo from expense_claim where receipt_text like ?")
			.param("%" + marker + "%")
			.query((rs, n) -> new String[] { rs.getString("id"), rs.getString("receipt_text"), rs.getString("memo") })
			.single();
		assertThat(claim[1]).doesNotContain(RAW_CARD).contains("3456");
		assertThat(claim[2]).doesNotContain(RAW_CARD).contains("3456");

		// 체크포인트(승인 대기 건만 행이 남는다)
		if (checkpointExpected) {
			List<String> snapshots = jdbc.sql("select snapshot::text from agent_checkpoint where run_id = ?")
				.param(claim[0])
				.query(String.class)
				.list();
			assertThat(snapshots).isNotEmpty().noneMatch(s -> s.contains(RAW_CARD));
		}

		// 감사 기록
		List<String> details = jdbc.sql("select detail::text from agent_audit_event where run_id = ? and detail is not null")
			.param(claim[0])
			.query(String.class)
			.list();
		assertThat(details).isNotEmpty().noneMatch(d -> d.contains(RAW_CARD));
	}

}
