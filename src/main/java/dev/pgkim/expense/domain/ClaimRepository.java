package dev.pgkim.expense.domain;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 경비 청구 저장소. JSON 컬럼은 Jackson으로 직렬화한다. */
@Repository
public class ClaimRepository {

	/** 청구 한 건의 저장 상태. */
	public record ClaimRow(UUID id, String sessionId, String employeeId, ClaimStatus status, String receiptText,
			@Nullable String memo, LocalDate referenceDate, @Nullable ExtractedExpense extracted,
			@Nullable Verdict verdict, List<Reason> reasons, @Nullable String approvalQuestion,
			@Nullable String decidedBy, @Nullable String decisionComment) {
	}

	private static final TypeReference<List<Reason>> REASONS = new TypeReference<>() {
	};

	private final JdbcClient jdbc;

	private final JsonMapper jsonMapper;

	public ClaimRepository(JdbcClient jdbc, JsonMapper jsonMapper) {
		this.jdbc = jdbc;
		this.jsonMapper = jsonMapper;
	}

	public void insert(UUID id, String sessionId, String employeeId, String receiptText, @Nullable String memo,
			LocalDate referenceDate) {
		this.jdbc.sql("""
				insert into expense_claim (id, session_id, employee_id, status, receipt_text, memo, reference_date)
				values (?, ?, ?, ?, ?, ?, ?)
				""")
			.params(id, sessionId, employeeId, ClaimStatus.RECEIVED.name(), receiptText, memo, referenceDate)
			.update();
	}

	public Optional<ClaimRow> findById(UUID id) {
		return this.jdbc.sql("""
				select id, session_id, employee_id, status, receipt_text, memo, reference_date,
				       extracted::text as extracted, verdict, reasons::text as reasons,
				       approval_question, decided_by, decision_comment
				from expense_claim where id = ?
				""").param(id).query(this::mapRow).optional();
	}

	public String findClaimant(UUID id) {
		return this.jdbc.sql("select employee_id from expense_claim where id = ?")
			.param(id)
			.query(String.class)
			.optional()
			.orElseThrow(() -> new IllegalStateException("청구를 찾을 수 없습니다: " + id));
	}

	public void saveOutcome(UUID id, ClaimStatus status, @Nullable ExtractedExpense extracted,
			@Nullable Verdict verdict, List<Reason> reasons, @Nullable String approvalQuestion) {
		this.jdbc.sql("""
				update expense_claim
				set status = ?, extracted = ?::jsonb, verdict = ?, reasons = ?::jsonb,
				    approval_question = ?, updated_at = now()
				where id = ?
				""")
			.params(status.name(), (extracted != null) ? this.jsonMapper.writeValueAsString(extracted) : null,
					(verdict != null) ? verdict.name() : null, this.jsonMapper.writeValueAsString(reasons),
					approvalQuestion, id)
			.update();
	}

	/** 현재 상태가 {@code from}일 때만 {@code to}로 바꾼다. 바뀐 행 수(0 또는 1)를 돌려준다. */
	public int transition(UUID id, ClaimStatus from, ClaimStatus to) {
		return this.jdbc.sql("update expense_claim set status = ?, updated_at = now() where id = ? and status = ?")
			.params(to.name(), id, from.name())
			.update();
	}

	private ClaimRow mapRow(ResultSet rs, int rowNum) throws SQLException {
		String extractedJson = rs.getString("extracted");
		String reasonsJson = rs.getString("reasons");
		String verdict = rs.getString("verdict");
		return new ClaimRow(rs.getObject("id", UUID.class), rs.getString("session_id"), rs.getString("employee_id"),
				ClaimStatus.valueOf(rs.getString("status")), rs.getString("receipt_text"), rs.getString("memo"),
				rs.getObject("reference_date", LocalDate.class),
				(extractedJson != null) ? this.jsonMapper.readValue(extractedJson, ExtractedExpense.class) : null,
				(verdict != null) ? Verdict.valueOf(verdict) : null,
				(reasonsJson != null) ? this.jsonMapper.readValue(reasonsJson, REASONS) : List.of(),
				rs.getString("approval_question"), rs.getString("decided_by"), rs.getString("decision_comment"));
	}

}
