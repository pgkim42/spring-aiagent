package dev.pgkim.expense;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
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
 * <p>
 * 정책 검토 에이전트의 시스템 프롬프트({@value #REVIEWER_MARKER})가 들어 있는 호출은 {@link ReviewerModel}로 보낸다.
 * 검토 에이전트는 병렬 가지에서 추출 에이전트와 동시에 돌 수 있어서, 한 스크립트 큐를 같이 쓰면 응답 순서가 스레드
 * 스케줄링에 좌우되기 때문이다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestModelConfiguration {

	static final String REVIEWER_MARKER = "[정책 검토 에이전트]";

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
				return route(models, prompt).call(prompt);
			}

			@Override
			public Flux<ChatResponse> stream(Prompt prompt) {
				return route(models, prompt).stream(prompt);
			}

			@Override
			public ChatOptions getOptions() {
				return models.current().getOptions();
			}

		};
	}

	private static ChatModel route(ScriptedModels models, Prompt prompt) {
		boolean review = prompt.getInstructions()
			.stream()
			.map(Message::getText)
			.anyMatch(t -> t != null && t.contains(REVIEWER_MARKER));
		return review ? models.reviewer() : models.current();
	}

	/** 테스트마다 새 {@link ScriptedChatModel}을 꽂아 쓰는 홀더. */
	public static class ScriptedModels {

		private volatile ScriptedChatModel current = new ScriptedChatModel();

		private final ReviewerModel reviewer = new ReviewerModel();

		/** 새 스크립트 모델로 교체하고 돌려준다. 각 테스트의 {@code @BeforeEach}에서 부른다. 검토 모델도 기본 상태로 되돌린다. */
		public ScriptedChatModel reset() {
			this.current = new ScriptedChatModel();
			this.reviewer.reset();
			return this.current;
		}

		public ScriptedChatModel current() {
			return this.current;
		}

		public ReviewerModel reviewer() {
			return this.reviewer;
		}

	}

	/** 정책 검토 에이전트용 모델. 기본 응답은 고정 JSON이고, 실패 모드를 켜면 호출마다 예외를 던진다. */
	public static class ReviewerModel implements ChatModel {

		static final String DEFAULT_REPLY = "{\"summary\":\"검토 의견(테스트)\",\"concerns\":[]}";

		private final List<Prompt> prompts = new CopyOnWriteArrayList<>();

		private final AtomicBoolean failing = new AtomicBoolean();

		public List<Prompt> prompts() {
			return prompts;
		}

		/** 이후 호출을 모두 실패시킨다. */
		public void alwaysFail() {
			failing.set(true);
		}

		void reset() {
			prompts.clear();
			failing.set(false);
		}

		@Override
		public ChatResponse call(Prompt prompt) {
			prompts.add(prompt);
			if (failing.get()) {
				throw new IllegalStateException("reviewer model unavailable (test)");
			}
			return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content(DEFAULT_REPLY).build())));
		}

		@Override
		public Flux<ChatResponse> stream(Prompt prompt) {
			try {
				return Flux.just(call(prompt));
			}
			catch (RuntimeException e) {
				return Flux.error(e);
			}
		}

		@Override
		public ChatOptions getOptions() {
			return ChatOptions.builder().build();
		}

	}

}
