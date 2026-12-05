package dev.pgkim.expense;

import org.springframework.ai.agent.test.ScriptedChatModel;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * 결정적 테스트용 모델. 테스트마다 {@link ScriptedChatModel}에 응답을 스크립트한다.
 * {@code test} 프로필은 {@code spring.ai.model.chat=none}으로 실제 OpenAI 채팅 모델 자동 구성을 끈다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestModelConfiguration {

	@Bean
	ScriptedChatModel scriptedChatModel() {
		return new ScriptedChatModel();
	}

}
