package dev.pgkim.expense.agent;

import dev.pgkim.expense.observability.ClaimMetrics;
import dev.pgkim.expense.observability.StageTokens;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;

import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.model.ModelCallInterceptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.CompositeResponseTextCleaner;
import org.springframework.ai.converter.MarkdownCodeBlockCleaner;
import org.springframework.ai.converter.ResponseTextCleaner;
import org.springframework.ai.converter.ThinkingTagCleaner;
import org.springframework.ai.converter.WhitespaceCleaner;
import org.springframework.stereotype.Component;

/**
 * 구조화 출력을 기대한 모델 응답이 JSON 객체로 읽히지 않으면 같은 프롬프트로 한 번만 다시 부른다.
 *
 * <p>
 * 청구 에이전트의 모델 호출(추출, 정책 검토)은 모두 구조화 출력을 요청한다. 라이브러리는 응답을 대화에 붙인 뒤에 변환하므로, 변환이
 * 실패한 노드를 다시 돌리면 깨진 응답이 대화에 남는다. 그래서 응답이 대화에 들어가기 전인 모델 호출 단계에서 거른다. 실제 평가에서 본
 * 사례는 응답 JSON이 중간에 잘린 경우였다(보류셋 98건 중 1건). 다시 받아도 깨져 있으면 그대로 돌려주므로 변환이 실패하고 청구는
 * FAILED가 된다. 그 뒤는 재시도 API가 맡는다.
 *
 * <p>
 * 형식은 맞는데 값이 틀린 응답은 다시 부르지 않는다. 그런 오류는 판정 규칙과 카드 대사가 거른다. 도구 호출 응답은 텍스트가 없으므로
 * 검사하지 않는다. 감사 기록보다 바깥에 끼워서 두 번의 호출이 모두 감사와 토큰에 남게 한다. 스트리밍 신청에서는 첫 응답의 조각이 이미
 * 화면에 흘러간 뒤 두 번째 응답이 이어서 흐른다.
 */
@Component
public class StructuredOutputRetryInterceptor implements ModelCallInterceptor {

	private static final Logger log = LoggerFactory.getLogger(StructuredOutputRetryInterceptor.class);

	/** {@code BeanOutputConverter}의 기본 정리기와 같은 순서다. 변환기가 받아 줄 응답을 여기서 깨졌다고 보지 않기 위해서다. */
	private static final ResponseTextCleaner CLEANER = CompositeResponseTextCleaner.builder()
		.addCleaner(new WhitespaceCleaner())
		.addCleaner(new ThinkingTagCleaner())
		.addCleaner(new MarkdownCodeBlockCleaner())
		.addCleaner(new WhitespaceCleaner())
		.build();

	private final ClaimMetrics metrics;

	public StructuredOutputRetryInterceptor(ClaimMetrics metrics) {
		this.metrics = metrics;
	}

	@Override
	public ChatResponse aroundModelCall(Joinpoint jp, Prompt prompt, ExecutionContext ctx) {
		ChatResponse response = jp.proceed(prompt, ctx);
		Generation result = response.getResult();
		if (result == null || isJsonObjectOrToolCall(result.getOutput(), ctx)) {
			return response;
		}
		String stage = StageTokens.stageOf(ctx.getPath());
		log.warn("model output is not a JSON object, calling the model again once: run={}, stage={}, finishReason={}",
				ctx.getRunId().runId(), stage, result.getMetadata().getFinishReason());
		this.metrics.recordOutputRetry(stage);
		return jp.proceed(prompt, ctx);
	}

	private static boolean isJsonObjectOrToolCall(AssistantMessage output, ExecutionContext ctx) {
		if (output.hasToolCalls()) {
			return true;
		}
		String text = output.getText();
		if (text == null) {
			return false;
		}
		try {
			return ctx.getJsonMapper().readTree(CLEANER.clean(text)).isObject();
		}
		catch (JacksonException ex) {
			return false;
		}
	}

}
