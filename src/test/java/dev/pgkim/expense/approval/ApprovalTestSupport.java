package dev.pgkim.expense.approval;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import dev.pgkim.expense.TestCards;
import dev.pgkim.expense.domain.CardTransaction;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import tools.jackson.databind.json.JsonMapper;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** 승인 테스트 공용 도우미. 공유 DB라 신청끼리 섞이지 않도록 가맹점과 금액을 매번 다르게 만든다. */
final class ApprovalTestSupport {

	private static final AtomicInteger SEQ = new AtomicInteger();

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private ApprovalTestSupport() {
	}

	/**
	 * 영수증과 카드 승인이 일치하고 참석자가 있는 20만 원대 식비를 제출한다(OVER_LIMIT → NEEDS_APPROVAL). 응답 ResultActions를
	 * 돌려준다.
	 */
	static ResultActions submitMeal(MockMvc mvc, ScriptedChatModel model, JdbcClient jdbc, String user)
			throws Exception {
		int amount = 200_000 + SEQ.incrementAndGet() * 10;
		String merchant = "승인테스트식당-" + UUID.randomUUID();
		String extraction = """
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T19:00:00","merchant":"%s","category":"MEAL","attendees":["김철수"],"note":null}"""
			.formatted(amount, merchant);
		model.reply(extraction);
		CardTransaction card = TestCards.matching(jdbc, user, extraction);
		return mvc.perform(post("/api/claims").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(TestCards.claimBody(card, "식사 영수증 %s %d원".formatted(merchant, amount))));
	}

	static UUID idOf(ResultActions submitted) throws Exception {
		String body = submitted.andReturn().getResponse().getContentAsString();
		return UUID.fromString(JSON.readTree(body).get("id").asString());
	}

	static ResultActions decide(MockMvc mvc, String user, Object id, boolean approved, String comment) throws Exception {
		return mvc.perform(post("/api/approvals/" + id).with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"approved":%s,"comment":"%s"}""".formatted(approved, comment)));
	}

}
