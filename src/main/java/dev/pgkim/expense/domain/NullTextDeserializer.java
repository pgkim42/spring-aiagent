package dev.pgkim.expense.domain;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.BeanProperty;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

import org.jspecify.annotations.Nullable;

/**
 * 모델이 모르는 값을 JSON null 대신 문자열 {@code "null"}이나 빈 문자열로 답할 때 null로 읽는다. 그 밖의 값은 필드 원래 타입의
 * 역직렬화기에 그대로 넘기므로, 형식이 틀린 값(예: 존재하지 않는 날짜)은 여전히 실패한다.
 * <p>
 * 추출 서브에이전트는 호출마다 새 {@code BeanOutputConverter}로 모델 답을 바꾸기 때문에 공용 JsonMapper 설정으로는 고칠 수
 * 없고, 대상 타입의 필드에 붙여야 한다.
 */
public final class NullTextDeserializer extends ValueDeserializer<Object> {

	private final @Nullable ValueDeserializer<Object> delegate;

	public NullTextDeserializer() {
		this(null);
	}

	private NullTextDeserializer(@Nullable ValueDeserializer<Object> delegate) {
		this.delegate = delegate;
	}

	@Override
	public ValueDeserializer<?> createContextual(DeserializationContext ctxt, BeanProperty property) {
		return new NullTextDeserializer(ctxt.findContextualValueDeserializer(property.getType(), property));
	}

	@Override
	public @Nullable Object deserialize(JsonParser p, DeserializationContext ctxt) {
		if (p.currentToken() == JsonToken.VALUE_STRING) {
			String text = p.getString().strip();
			if (text.isEmpty() || text.equalsIgnoreCase("null")) {
				return null;
			}
		}
		if (this.delegate == null) {
			throw new IllegalStateException("NullTextDeserializer는 필드에 붙여서만 쓴다");
		}
		return this.delegate.deserialize(p, ctxt);
	}

}
