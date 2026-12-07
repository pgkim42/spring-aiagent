package dev.pgkim.expense.assistant;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;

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
import org.springframework.test.web.servlet.ResultActions;

import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 어시스턴트 대화가 세션 ID(assistant:<username>) 단위로 이어지고, 사용자끼리 섞이지 않으며, 마스킹된 채 저장되는지 확인한다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class AssistantSessionTest {

	private static final String CARD = "1234-5678-9012-3456";

	private static final JsonMapper JSON = JsonMapper.builder().build();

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

	private ResultActions send(String user, String message) throws Exception {
		return mvc.perform(post("/api/assistant/messages").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(JSON.writeValueAsString(java.util.Map.of("message", message))));
	}

	private static String textOf(Prompt prompt) {
		StringBuilder sb = new StringBuilder();
		for (Message m : prompt.getInstructions()) {
			sb.append(m.getText()).append('\n');
		}
		return sb.toString();
	}

	private List<String> eventTexts(String sessionId) {
		return jdbc.sql("select coalesce(message_content, '') || ' ' || coalesce(payload::text, '') "
				+ "from AI_SESSION_EVENT where session_id = :sid")
			.param("sid", sessionId)
			.query(String.class)
			.list();
	}

	@Test
	void conversationContinuesWithinSessionAndDoesNotLeakToOtherUsers() throws Exception {
		model.reply("답변 알파");
		send("alice", "첫 질문 알파").andExpect(status().isOk()).andExpect(jsonPath("$.reply").value("답변 알파"));

		model.reply("답변 베타");
		send("alice", "두 번째 질문").andExpect(status().isOk()).andExpect(jsonPath("$.reply").value("답변 베타"));

		List<Prompt> prompts = model.getPrompts();
		assertThat(prompts).hasSize(2);
		String last = textOf(prompts.get(prompts.size() - 1));
		assertThat(last).contains("첫 질문 알파").contains("답변 알파").contains("두 번째 질문");

		model.reply("ok");
		send("bob", "밥 질문").andExpect(status().isOk());

		prompts = model.getPrompts();
		assertThat(prompts).hasSize(3);
		String bobPrompt = textOf(prompts.get(prompts.size() - 1));
		assertThat(bobPrompt).contains("밥 질문").doesNotContain("알파");
	}

	@Test
	void conversationIsPersistedInSessionTables() throws Exception {
		// 표식에 숫자를 넣지 않는다. 무작위 UUID의 숫자가 카드번호처럼 이어지면 마스킹되어 찾을 수 없게 된다.
		String marker = "영속성-표식-가나다";
		model.reply("저장 확인");
		send("alice", marker).andExpect(status().isOk());

		assertThat(eventTexts("assistant:alice")).anyMatch(row -> row.contains(marker));
	}

	@Test
	void cardNumberIsMaskedBeforePromptAndBeforeSessionStorage() throws Exception {
		String marker = "카드질문-표식-라마바";
		model.reply("확인했습니다");
		send("alice", marker + " 카드 " + CARD + " 입니다").andExpect(status().isOk());

		List<Prompt> prompts = model.getPrompts();
		assertThat(prompts).isNotEmpty();
		for (Prompt prompt : prompts) {
			assertThat(textOf(prompt)).doesNotContain(CARD);
		}

		List<String> rows = eventTexts("assistant:alice");
		assertThat(rows).anyMatch(row -> row.contains(marker));
		assertThat(rows).noneMatch(row -> row.contains(CARD));
	}

}
