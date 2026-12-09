package dev.pgkim.expense.card;

import java.util.UUID;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 카드사 승인 내역 입구. 고정 시계는 2026-12-05T10:00(Asia/Seoul)이다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class CardFeedApiTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcClient jdbc;

	private static String approval(String approvalNo, String employeeId, String amount, String currency,
			String approvedAt) {
		return """
				{"approvalNo":"%s","employeeId":"%s","amount":%s,"currency":"%s","approvedAt":"%s","merchant":"카드사가맹점"}"""
			.formatted(approvalNo, employeeId, amount, currency, approvedAt);
	}

	private ResultActions send(String user, String body) throws Exception {
		return mvc.perform(post("/api/card-feed/approvals").with(httpBasic(user, "pass"))
			.contentType(MediaType.APPLICATION_JSON)
			.content(body));
	}

	private static String newApprovalNo() {
		return "FEED-" + UUID.randomUUID();
	}

	private int rows(String approvalNo) {
		return jdbc.sql("select count(*) from card_transaction where approval_no = ?")
			.param(approvalNo)
			.query(Integer.class)
			.single();
	}

	@Test
	void issuerApprovalBecomesClaimableOnlyForThatEmployee() throws Exception {
		String body = send("cardco", approval(newApprovalNo(), "alice", "18200", "KRW", "2026-12-04T08:15:00"))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.employeeId").value("alice"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String id = JSON.readTree(body).get("id").asString();

		mvc.perform(get("/api/card-transactions").with(httpBasic("alice", "pass")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[*].id").value(hasItem(id)));
		mvc.perform(get("/api/card-transactions").with(httpBasic("carol", "pass")))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$[*].id").value(not(hasItem(id))));
	}

	@Test
	void resendingTheSameApprovalReturnsTheStoredOne() throws Exception {
		String approvalNo = newApprovalNo();
		String body = approval(approvalNo, "alice", "18200", "KRW", "2026-12-04T08:15:00");
		String firstId = JSON.readTree(send("cardco", body).andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString()).get("id").asString();

		send("cardco", body).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(firstId));

		assertThat(rows(approvalNo)).isEqualTo(1);
	}

	@ParameterizedTest
	@CsvSource({ "2026-12-04T08:15:00.123456789, 2026-12-04T08:15:00.123457",
			"2026-12-04T08:15:00.999999999, 2026-12-04T08:15:01" })
	void resendingAnApprovalWithNanosecondsReturnsTheStoredOne(String approvedAt, String storedTime) throws Exception {
		String approvalNo = newApprovalNo();
		String body = approval(approvalNo, "alice", "18200", "KRW", approvedAt);
		var created = JSON.readTree(send("cardco", body).andExpect(status().isCreated())
			.andReturn()
			.getResponse()
			.getContentAsString());

		send("cardco", body).andExpect(status().isOk())
			.andExpect(jsonPath("$.id").value(created.get("id").asString()))
			.andExpect(jsonPath("$.approvedAt").value(storedTime));
		assertThat(created.get("approvedAt").asString()).isEqualTo(storedTime);
		assertThat(rows(approvalNo)).isEqualTo(1);
	}

	@Test
	void sameApprovalNoWithDifferentContentIsConflict() throws Exception {
		String approvalNo = newApprovalNo();
		send("cardco", approval(approvalNo, "alice", "18200", "KRW", "2026-12-04T08:15:00"))
			.andExpect(status().isCreated());

		send("cardco", approval(approvalNo, "alice", "99000", "KRW", "2026-12-04T08:15:00"))
			.andExpect(status().isConflict());

		assertThat(jdbc.sql("select amount from card_transaction where approval_no = ?")
			.param(approvalNo)
			.query(java.math.BigDecimal.class)
			.single()).isEqualByComparingTo("18200");
	}

	@Test
	void employeesCannotSendApprovalsAndIssuerCannotClaim() throws Exception {
		String approvalNo = newApprovalNo();
		send("alice", approval(approvalNo, "alice", "18200", "KRW", "2026-12-04T08:15:00"))
			.andExpect(status().isForbidden());
		send("bob", approval(approvalNo, "alice", "18200", "KRW", "2026-12-04T08:15:00"))
			.andExpect(status().isForbidden());
		mvc.perform(get("/api/claims").with(httpBasic("cardco", "pass"))).andExpect(status().isForbidden());

		assertThat(rows(approvalNo)).isZero();
	}

	@ParameterizedTest(name = "{0} {1} {2}")
	@CsvSource({ "100.5, KRW, 2026-12-04T08:15:00", "12.345, USD, 2026-12-04T08:15:00",
			"1000, XYZ, 2026-12-04T08:15:00", "0, KRW, 2026-12-04T08:15:00", "-500, KRW, 2026-12-04T08:15:00",
			"1000, krw, 2026-12-04T08:15:00", "1000, KRW, 2026-12-05T10:01:00" })
	void malformedApprovalIsRejected(String amount, String currency, String approvedAt) throws Exception {
		String approvalNo = newApprovalNo();

		send("cardco", approval(approvalNo, "alice", amount, currency, approvedAt)).andExpect(status().isBadRequest());

		assertThat(rows(approvalNo)).isZero();
	}

	@ParameterizedTest(name = "{0} {1}")
	@CsvSource({ "12.50, USD", "1800, JPY", "1000.00, KRW" })
	void amountWithinCurrencyUnitIsAccepted(String amount, String currency) throws Exception {
		send("cardco", approval(newApprovalNo(), "alice", amount, currency, "2026-12-05T10:00:00"))
			.andExpect(status().isCreated());
	}

	@Test
	void unknownEmployeeIsUnprocessable() throws Exception {
		String approvalNo = newApprovalNo();

		send("cardco", approval(approvalNo, "mallory", "18200", "KRW", "2026-12-04T08:15:00"))
			.andExpect(status().isUnprocessableContent());

		assertThat(rows(approvalNo)).isZero();
	}

}
