package dev.pgkim.expense;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import reactor.core.publisher.Flux;

/**
 * 결정적 테스트용 모델 구성. {@code test} 프로필은 {@code spring.ai.model.chat=none}으로 실제 OpenAI 채팅 모델
 * 자동 구성을 끄고, 여기서 등록한 {@link ChatModel}이 그 자리를 대신한다.
 * <p>
 * {@link ScriptedChatModel}에는 스크립트를 지우는 메서드가 없다. 그래서 테스트마다
 * {@link ScriptedModels#reset()}으로 새 인스턴스를 받아 응답을 스크립트한다. 스프링 컨텍스트는 재사용된다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestModelConfiguration {

	@Bean
	ScriptedModels scriptedModels() {
		return new ScriptedModels();
	}

	@Bean
	@Primary
	ChatModel chatModel(ScriptedModels models) {
		return new ChatModel() {

			@Override
			public ChatResponse call(Prompt prompt) {
				return models.current().call(prompt);
			}

			@Override
			public Flux<ChatResponse> stream(Prompt prompt) {
				return models.current().stream(prompt);
			}

			@Override
			public ChatOptions getOptions() {
				return models.current().getOptions();
			}

		};
	}

	/** 테스트마다 새 {@link ScriptedChatModel}을 꽂아 쓰는 홀더. */
	public static class ScriptedModels {

		private volatile ScriptedChatModel current = new ScriptedChatModel();

		/** 새 스크립트 모델로 교체하고 돌려준다. 각 테스트의 {@code @BeforeEach}에서 부른다. */
		public ScriptedChatModel reset() {
			this.current = new ScriptedChatModel();
			return this.current;
		}

		public ScriptedChatModel current() {
			return this.current;
		}

	}

}
