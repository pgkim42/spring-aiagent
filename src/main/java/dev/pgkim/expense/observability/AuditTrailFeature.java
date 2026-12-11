package dev.pgkim.expense.observability;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.ExecutionPipeline;
import org.springframework.ai.agent.Feature;
import org.springframework.ai.agent.graph.NodeInterceptor;
import org.springframework.ai.agent.model.ModelCallInterceptor;
import org.springframework.ai.agent.tools.ToolCallInterceptor;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 에이전트 실행의 감사 기록을 {@code agent_audit_event}에 남긴다.
 *
 * <p>리스너 이벤트에는 run id가 없으므로, ExecutionContext를 볼 수 있는 인터셉터에서 기록한다.
 * 인터셉터는 호출 스레드에서 인라인으로 실행되며, 이후 병렬 분기가 생겨도 안전하도록 상태를 갖지 않고
 * 스레드 안전해야 한다. 모든 detail은 {@link PiiMasker#mask}를 거친 뒤 저장하고, 프롬프트 본문은 저장하지 않는다.
 */
@Component
public class AuditTrailFeature implements Feature {

	private static final int MAX_DETAIL = 2_000;

	private final JdbcClient jdbc;

	private final ClaimMetrics metrics;

	public AuditTrailFeature(JdbcClient jdbc, ClaimMetrics metrics) {
		this.jdbc = jdbc;
		this.metrics = metrics;
	}

	/** 실행 하나가 지금까지 단계별로 쓴 토큰. 재시도·재개로 같은 실행 ID가 여러 번 돌았으면 모두 더한다. */
	public List<StageTokens> tokensByStage(String runId) {
		return this.jdbc.sql("""
				SELECT split_part(path, '/', 1) AS stage, coalesce(sum(prompt_tokens), 0) AS prompt,
				       coalesce(sum(completion_tokens), 0) AS completion
				FROM agent_audit_event
				WHERE run_id = :runId AND event_type = 'MODEL_CALLED'
				GROUP BY 1 ORDER BY 1""")
			.param("runId", runId)
			.query((rs, i) -> new StageTokens(rs.getString("stage"), rs.getLong("prompt"), rs.getLong("completion")))
			.list();
	}

	@Override
	public void install(ExecutionPipeline.Builder builder) {
		builder.installInterceptor((NodeInterceptor) this::aroundNode);
		builder.installInterceptor((ToolCallInterceptor) this::aroundTool);
		builder.installInterceptor((ModelCallInterceptor) this::aroundModel);
	}

	private Object aroundNode(NodeInterceptor.Joinpoint jp, org.springframework.ai.graph.Node<Object, Object> node,
			Object input, ExecutionContext ctx) {
		Object output;
		try {
			output = jp.proceed(node, input, ctx);
		}
		catch (RuntimeException ex) {
			record(ctx, "NODE_FAILED", node.getName(), json(ctx, Map.of("error", ex.getClass().getSimpleName())));
			throw ex;
		}
		record(ctx, "NODE_COMPLETED", node.getName(), json(ctx, Map.of("output", text(ctx, output))));
		return output;
	}

	private String aroundTool(ToolCallInterceptor.Joinpoint jp, String name, String arguments, ExecutionContext ctx) {
		String result;
		try {
			result = jp.proceed(name, arguments, ctx);
		}
		catch (RuntimeException ex) {
			record(ctx, "TOOL_FAILED", name, json(ctx, Map.of("error", ex.getClass().getSimpleName())));
			throw ex;
		}
		Map<String, String> detail = new LinkedHashMap<>();
		detail.put("arguments", clip(arguments));
		detail.put("result", clip(result));
		record(ctx, "TOOL_CALLED", name, json(ctx, detail));
		return result;
	}

	private ChatResponse aroundModel(ModelCallInterceptor.Joinpoint jp, org.springframework.ai.chat.prompt.Prompt prompt,
			ExecutionContext ctx) {
		ChatResponse response;
		try {
			response = jp.proceed(prompt, ctx);
		}
		catch (RuntimeException ex) {
			record(ctx, "MODEL_FAILED", null, json(ctx, Map.of("error", ex.getClass().getSimpleName())));
			throw ex;
		}
		Usage usage = response != null && response.getMetadata() != null ? response.getMetadata().getUsage() : null;
		// 프롬프트 본문은 남기지 않고 메시지 수만 기록한다.
		this.jdbc.sql("""
				INSERT INTO agent_audit_event (run_id, path, event_type, name, detail, prompt_tokens, completion_tokens)
				VALUES (:runId, :path, 'MODEL_CALLED', NULL, CAST(:detail AS jsonb), :promptTokens, :completionTokens)""")
			.param("runId", ctx.getRunId().runId())
			.param("path", String.valueOf(ctx.getPath()))
			.param("detail", PiiMasker.mask("{\"messages\":" + prompt.getInstructions().size() + "}"))
			.param("promptTokens", usage == null ? null : usage.getPromptTokens(), java.sql.Types.INTEGER)
			.param("completionTokens", usage == null ? null : usage.getCompletionTokens(), java.sql.Types.INTEGER)
			.update();
		if (usage != null) {
			this.metrics.recordModelCall(StageTokens.stageOf(ctx.getPath()), usage);
		}
		return response;
	}

	private void record(ExecutionContext ctx, String type, @Nullable String name, String detail) {
		this.jdbc.sql("""
				INSERT INTO agent_audit_event (run_id, path, event_type, name, detail)
				VALUES (:runId, :path, :type, :name, CAST(:detail AS jsonb))""")
			.param("runId", ctx.getRunId().runId())
			.param("path", String.valueOf(ctx.getPath()))
			.param("type", type)
			.param("name", name)
			.param("detail", detail)
			.update();
	}

	/** 값을 자르고 마스킹한 뒤 JSON으로 만든다. 자른 뒤에 직렬화하므로 항상 유효한 JSON이다. */
	private static String json(ExecutionContext ctx, Map<String, String> fields) {
		Map<String, String> masked = new LinkedHashMap<>();
		fields.forEach((k, v) -> masked.put(k, PiiMasker.mask(v)));
		return ctx.getJsonMapper().writeValueAsString(masked);
	}

	private static String text(ExecutionContext ctx, @Nullable Object value) {
		if (value == null) {
			return "null";
		}
		try {
			return clip(ctx.getJsonMapper().writeValueAsString(value));
		}
		catch (RuntimeException ex) {
			return clip(String.valueOf(value));
		}
	}

	private static String clip(@Nullable String value) {
		if (value == null) {
			return "";
		}
		return value.length() <= MAX_DETAIL ? value : value.substring(0, MAX_DETAIL);
	}

}
