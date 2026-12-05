package dev.pgkim.expense.approval;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import tools.jackson.databind.json.JsonMapper;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** 승인 테스트 공용 도우미. 공유 DB라 중복 탐지에 걸리지 않도록 가맹점·금액을 매번 다르게 만든다. */
final class ApprovalTestSupport {

	private static final AtomicInteger SEQ = new AtomicInteger();

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private ApprovalTestSupport() {
	}

	/** 참석자가 있는 20만 원대 식비를 제출한다(OVER_LIMIT → NEEDS_APPROVAL). 응답 ResultActions를 돌려준다. */
	static ResultActions submitMeal(MockMvc mvc, ScriptedChatModel model, String user) throws Exception {
		int amount = 200_000 + SEQ.incrementAndGet() * 10 + (int) (Math.random() * 9);
		String merchant = "승인테스트식당-" + UUID.randomUUID();
		model.reply("""
				{"amount":%d,"currency":"KRW","spentAt":"2026-12-04T19:00:00","merchant":"%s","category":"MEAL","attendees":["김철수"],"note":null}"""
			.formatted(amount, merchant));
		return mvc.perform(post("/api/claims").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"receiptText":"식사 영수증 %s %d원"}""".formatted(merchant, amount)));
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
