package dev.pgkim.expense.connectivity;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestcontainersConfiguration;

import org.springframework.ai.agent.chatclient.ChatClientAgent;
import org.springframework.ai.agent.graph.ModelGraphAgent;
import org.springframework.ai.agent.graph.builtins.ToolCallLoop;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 1단계 연결 스파이크: CLIProxyAPI를 거쳐 평문, 구조화 출력, 도구 호출, 두 종류의 에이전트가 동작하는지 확인한다.
 * 실제 모델을 부르므로 {@code ./gradlew llmTest}에서만 실행된다.
 */
@Tag("llm")
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ModelConnectivityLlmTest {

	@Autowired
	ChatModel chatModel;

	record Probe(String city, int population, String country) {
	}

	static class SecretTools {

		@Tool(description = "Returns today's secret code word")
		String secretCode() {
			return "ZEBRA-42";
		}

	}

	@Test
	void plainText() {
		String answer = ChatClient.create(this.chatModel).prompt().user("Reply with the single word: pong").call().content();
		assertThat(answer).isNotBlank();
	}

	@Test
	void structuredOutput() {
		Probe probe = ChatClient.create(this.chatModel)
			.prompt()
			.user("Give the city Seoul, its approximate population and its country.")
			.call()
			.entity(Probe.class);
		assertThat(probe).isNotNull();
		assertThat(probe.city()).containsIgnoringCase("seoul");
		assertThat(probe.population()).isPositive();
		assertThat(probe.country()).isNotBlank();
	}

	@Test
	void toolCalling() {
		String answer = ChatClient.create(this.chatModel)
			.prompt()
			.user("Call the secretCode tool and tell me the code word exactly.")
			.tools(new SecretTools())
			.call()
			.content();
		assertThat(answer).contains("ZEBRA-42");
	}

	@Test
	void chatClientAgentStructured() {
		Probe probe = ChatClientAgent.of(ChatClient.create(this.chatModel), Probe.class)
			.result("Give the city Busan, its approximate population and its country.")
			.output();
		assertThat(probe).isNotNull();
		assertThat(probe.city()).containsIgnoringCase("busan");
	}

	@Test
	void modelGraphAgentWithTools() {
		Probe probe = ModelGraphAgent.builder(ToolCallLoop.create(Probe.class), this.chatModel)
			.tools(new SecretTools())
			.build()
			.result("Call the secretCode tool, then answer with city set to the code word, population 1 and country Korea.")
			.output();
		assertThat(probe).isNotNull();
		assertThat(probe.city()).contains("ZEBRA-42");
	}

}
