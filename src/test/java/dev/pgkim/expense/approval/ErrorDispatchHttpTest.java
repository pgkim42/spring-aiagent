package dev.pgkim.expense.approval;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 서버에서는 ResponseStatusException이 /error 디스패치를 일으킨다. MockMvc는 이를 수행하지 않으므로
 * 오류 디스패치가 보안 규칙에 막혀 403으로 덮이는지 실제 HTTP로 확인한다.
 */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ErrorDispatchHttpTest {

	@LocalServerPort
	int port;

	private RestClient client() {
		return RestClient.builder()
			.baseUrl("http://localhost:" + this.port)
			.defaultStatusHandler(HttpStatusCode::isError, (request, response) -> {
			})
			.build();
	}

	private static String basic(String user) {
		return "Basic " + Base64.getEncoder().encodeToString((user + ":pass").getBytes(StandardCharsets.UTF_8));
	}

	@Test
	void missingApprovalClaimIsNotFoundNotForbidden() {
		HttpStatusCode status = client().post()
			.uri("/api/approvals/{id}", UUID.randomUUID())
			.header(HttpHeaders.AUTHORIZATION, basic("bob"))
			.contentType(MediaType.APPLICATION_JSON)
			.body("{\"approved\":true}")
			.retrieve()
			.toBodilessEntity()
			.getStatusCode();

		assertThat(status.value()).isEqualTo(404);
	}

	@Test
	void missingClaimIsNotFoundNotForbidden() {
		HttpStatusCode status = client().get()
			.uri("/api/claims/{id}", UUID.randomUUID())
			.header(HttpHeaders.AUTHORIZATION, basic("alice"))
			.retrieve()
			.toBodilessEntity()
			.getStatusCode();

		assertThat(status.value()).isEqualTo(404);
	}

}
