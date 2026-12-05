package dev.pgkim.expense.observability;

import java.util.ArrayList;
import java.util.List;

import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.model.ModelCallInterceptor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.stereotype.Component;

/**
 * 모델 호출 직전 방어선. 모델로 나가는 사용자 메시지(UserMessage)의 본문만 한 번 더 마스킹한다.
 * 도구 결과와 이전 상태는 이미 마스킹되어 저장된 값을 읽으므로 여기서 다시 가리지 않는다.
 */
@Component
public class PiiMaskingInterceptor implements ModelCallInterceptor {

	@Override
	public ChatResponse aroundModelCall(Joinpoint jp, Prompt prompt, ExecutionContext ctx) {
		List<Message> masked = new ArrayList<>(prompt.getInstructions().size());
		for (Message message : prompt.getInstructions()) {
			masked.add(message instanceof UserMessage user ? maskUser(user) : message);
		}
		return jp.proceed(new Prompt(masked, prompt.getOptions()), ctx);
	}

	private static UserMessage maskUser(UserMessage user) {
		String text = user.getText();
		String maskedText = PiiMasker.mask(text);
		if (text == null || text.equals(maskedText)) {
			return user;
		}
		return UserMessage.builder().text(maskedText).media(user.getMedia()).metadata(user.getMetadata()).build();
	}

}
