package dev.pgkim.expense.connectivity;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.openai.autoconfigure.OpenAiCommonProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiResponsesChatAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 운영 설정({@code application.yml})으로 자동 구성한 채팅 모델이 일시 오류는 재시도하고, 요청 오류는 재시도하지 않으며, 응답이
 * 오지 않으면 제한 시간에 끊는지 가짜 OpenAI 서버로 확인한다. 재시도 자체는 OpenAI Java SDK의 기능이라, 여기서는 우리 설정이 그
 * 기능을 실제로 켜고 있는지와 시도마다 지표가 남는지를 본다. 서버가 {@code Retry-After-Ms: 0}을 보내므로 백오프 대기 없이 바로
 * 재시도한다.
 */
class ModelRetryTest {

	private static final String RESPONSE = """
			{"id":"resp_test","object":"response","created_at":1765400000,"status":"completed","model":"test-model",
			 "output":[{"type":"message","id":"msg_test","status":"completed","role":"assistant",
			   "content":[{"type":"output_text","text":"안녕","annotations":[]}]}],
			 "parallel_tool_calls":true,"tool_choice":"auto","tools":[],"error":null,"incomplete_details":null,
			 "instructions":null,"metadata":{},"temperature":1.0,"top_p":1.0,
			 "usage":{"input_tokens":5,"input_tokens_details":{"cached_tokens":0},
			          "output_tokens":2,"output_tokens_details":{"reasoning_tokens":0},"total_tokens":7}}""";

	/** 서버가 차례로 돌려줄 상태 코드. 다 쓰면 500을 돌려준다. */
	private final Queue<Integer> statuses = new ConcurrentLinkedQueue<>();

	private final AtomicInteger requests = new AtomicInteger();

	private final CountDownLatch release = new CountDownLatch(1);

	private volatile boolean hang;

	private HttpServer server;

	@BeforeEach
	void startServer() throws IOException {
		this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		this.server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
		this.server.createContext("/v1/responses", this::handle);
		this.server.start();
	}

	@AfterEach
	void stopServer() {
		this.release.countDown();
		this.server.stop(0);
	}

	@Test
	void retriesThrottlingAndServerErrorsUntilTheModelAnswers() {
		this.statuses.addAll(List.of(429, 503, 200));
		runner().run((context) -> {
			String text = context.getBean(ChatModel.class).call(new Prompt("인사해 줘")).getResult().getOutput().getText();

			assertThat(text).isEqualTo("안녕");
			assertThat(this.requests).hasValue(3);
			// 재시도는 SDK 안에서 조용히 일어나지만 시도마다 상태 코드가 지표에 남는다.
			MeterRegistry meters = context.getBean(MeterRegistry.class);
			assertThat(attempts(meters, "429")).isEqualTo(1);
			assertThat(attempts(meters, "503")).isEqualTo(1);
			assertThat(attempts(meters, "200")).isEqualTo(1);
		});
	}

	@Test
	void doesNotRetryARejectedRequest() {
		this.statuses.addAll(List.of(400, 200));
		runner().run((context) -> {
			assertThatThrownBy(() -> context.getBean(ChatModel.class).call(new Prompt("인사해 줘")))
				.isInstanceOf(RuntimeException.class);
			assertThat(this.requests).hasValue(1);
		});
	}

	@Test
	void givesUpAfterTheConfiguredNumberOfRetries() {
		runner().run((context) -> {
			int maxRetries = context.getBean(OpenAiCommonProperties.class).getMaxRetries();
			assertThat(maxRetries).isPositive();

			assertThatThrownBy(() -> context.getBean(ChatModel.class).call(new Prompt("인사해 줘")))
				.isInstanceOf(RuntimeException.class);
			assertThat(this.requests).hasValue(1 + maxRetries);
		});
	}

	@Test
	void abandonsAnAttemptThatExceedsTheTimeout() {
		this.hang = true;
		runner().withPropertyValues("spring.ai.openai.timeout=300ms", "spring.ai.openai.max-retries=0")
			.run((context) -> {
				long started = System.nanoTime();
				assertThatThrownBy(() -> context.getBean(ChatModel.class).call(new Prompt("인사해 줘")))
					.isInstanceOf(RuntimeException.class);
				// 서버는 테스트가 끝날 때까지 답하지 않으므로, 호출이 돌아왔다는 것 자체가 제한 시간에 끊겼다는 뜻이다.
				assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)).isLessThan(10);
				assertThat(this.requests).hasValue(1);
			});
	}

	private ApplicationContextRunner runner() {
		MeterRegistry meters = new SimpleMeterRegistry();
		return new ApplicationContextRunner().withInitializer(new ConfigDataApplicationContextInitializer())
			.withConfiguration(AutoConfigurations.of(ToolCallingAutoConfiguration.class,
					OpenAiResponsesChatAutoConfiguration.class))
			.withBean(MeterRegistry.class, () -> meters)
			.withBean(ObservationRegistry.class, () -> observations(meters))
			.withPropertyValues(
					"spring.ai.openai.base-url=http://127.0.0.1:" + this.server.getAddress().getPort() + "/v1",
					"spring.ai.openai.api-key=test-key", "spring.ai.openai.responses.model=test-model");
	}

	private static ObservationRegistry observations(MeterRegistry meters) {
		ObservationRegistry registry = ObservationRegistry.create();
		registry.observationConfig().observationHandler(new DefaultMeterObservationHandler(meters));
		return registry;
	}

	private static long attempts(MeterRegistry meters, String status) {
		return meters.find("okhttp.requests").tag("status", status).timers().stream().mapToLong(Timer::count).sum();
	}

	private void handle(HttpExchange exchange) throws IOException {
		exchange.getRequestBody().readAllBytes();
		this.requests.incrementAndGet();
		if (this.hang) {
			try {
				this.release.await();
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
			return;
		}
		Integer next = this.statuses.poll();
		int status = (next != null) ? next : 500;
		byte[] body = (status == 200 ? RESPONSE : "{\"error\":{\"message\":\"fake " + status + "\"}}")
			.getBytes(StandardCharsets.UTF_8);
		exchange.getResponseHeaders().add("Content-Type", "application/json");
		exchange.getResponseHeaders().add("Retry-After-Ms", "0");
		exchange.sendResponseHeaders(status, body.length);
		exchange.getResponseBody().write(body);
		exchange.close();
	}

}
