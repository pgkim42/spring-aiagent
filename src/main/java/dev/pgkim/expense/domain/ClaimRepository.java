package dev.pgkim.expense.domain;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import dev.pgkim.expense.agent.review.PolicyNotes;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 경비 청구 저장소. JSON 컬럼은 Jackson으로 직렬화한다. */
@Repository
public class ClaimRepository {

	/** 청구 한 건의 저장 상태. {@code decisionApproved}는 관리자의 승인(true)/반려(false)이며 결정 전이거나 V6 이전 결정이면 null이다. */
	public record ClaimRow(UUID id, String sessionId, String employeeId, ClaimStatus status, String receiptText,
			@Nullable String memo, LocalDate referenceDate, @Nullable ExtractedExpense extracted,
			@Nullable Verdict verdict, List<Reason> reasons, @Nullable String approvalQuestion,
			@Nullable String decidedBy, @Nullable String decisionComment, @Nullable Boolean decisionApproved,
			@Nullable PolicyNotes reviewNotes) {
	}

	/**
	 * 진행 중 상태(RECEIVED, DECIDING)가 이 시간보다 오래 바뀌지 않으면 처리하던 프로세스가 죽은 것으로 본다. 정상 실행은
	 * 모델 호출을 포함해도 수십 초 안에 끝나므로, 아직 처리 중인 건을 재시도가 가로채지 않을 만큼 넉넉하게 잡는다.
	 */
	public static final Duration STALE_AFTER = Duration.ofMinutes(5);

	/** 최근 신청 목록용 요약. 추출 전 청구는 금액·가맹점·사용 시각이 null이다. */
	public record RecentClaim(UUID id, ClaimStatus status, @Nullable BigDecimal amount, @Nullable String merchant,
			@Nullable LocalDateTime spentAt) {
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
				       approval_question, decided_by, decision_comment, decision_approved,
				       review_notes::text as review_notes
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

	/** 정책 검토 의견을 저장한다. null이면 지운다. 판정과 무관한 참고 정보다. */
	public void saveReviewNotes(UUID id, @Nullable PolicyNotes notes) {
		this.jdbc.sql("update expense_claim set review_notes = ?::jsonb, updated_at = now() where id = ?")
			.params((notes != null) ? this.jsonMapper.writeValueAsString(notes) : null, id)
			.update();
	}

	/** 접수 단계(RECEIVED) 청구만 FAILED로 바꾼다. 이미 결과가 기록된 청구는 건드리지 않는다. 바뀐 행 수(0 또는 1)를 돌려준다. */
	public int markFailed(UUID id) {
		return this.jdbc.sql("update expense_claim set status = ?, updated_at = now() where id = ? and status = ?")
			.params(ClaimStatus.FAILED.name(), id, ClaimStatus.RECEIVED.name())
			.update();
	}

	/** 클라이언트가 스트림을 끊은 접수 단계 청구를 FAILED로 표시한다. 바뀐 행 수(0 또는 1)를 돌려준다. */
	public int markCancelled(UUID id) {
		return this.jdbc.sql("""
				update expense_claim
				set status = ?, decision_comment = ?, updated_at = now()
				where id = ? and status = ?
				""")
			.params(ClaimStatus.FAILED.name(), "cancelled by client", id, ClaimStatus.RECEIVED.name())
			.update();
	}

	/** 현재 상태가 {@code from}일 때만 {@code to}로 바꾼다. 바뀐 행 수(0 또는 1)를 돌려준다. */
	public int transition(UUID id, ClaimStatus from, ClaimStatus to) {
		return this.jdbc.sql("update expense_claim set status = ?, updated_at = now() where id = ? and status = ?")
			.params(to.name(), id, from.name())
			.update();
	}

	/** 본인의 승인 대기 청구만 CANCELLED로 바꾼다. 바뀐 행 수(0 또는 1)를 돌려준다. */
	public int cancelPending(UUID id, String employeeId) {
		return this.jdbc.sql("""
				update expense_claim set status = 'CANCELLED', updated_at = now()
				where id = ? and employee_id = ? and status = 'PENDING_APPROVAL'
				""").params(id, employeeId).update();
	}

	/** 관리자 결정을 기록하며 PENDING_APPROVAL → DECIDING으로 선점한다. 바뀐 행 수(0 또는 1)를 돌려준다. */
	public int markDeciding(UUID id, String managerId, boolean approved, @Nullable String comment) {
		return this.jdbc.sql("""
				update expense_claim
				set status = ?, decided_by = ?, decision_approved = ?, decision_comment = ?, updated_at = now()
				where id = ? and status = ?
				""")
			.params(ClaimStatus.DECIDING.name(), managerId, approved, comment, id, ClaimStatus.PENDING_APPROVAL.name())
			.update();
	}

	/**
	 * 관리자 결정 전에 멈춘 본인 청구를 다시 실행하려고 RECEIVED로 선점한다. 대상은 FAILED이거나, RECEIVED인 채
	 * {@link #STALE_AFTER}보다 오래 멈춘 건이다. 동시에 두 번 불러도 한 번만 1을 돌려준다.
	 */
	public int claimForRetry(UUID id, String employeeId) {
		return this.jdbc.sql("""
				update expense_claim set status = 'RECEIVED', updated_at = now()
				where id = ? and employee_id = ? and decided_by is null
				  and (status = 'FAILED'
				       or (status = 'RECEIVED' and updated_at < now() - make_interval(secs => ?)))
				""").params(id, employeeId, STALE_AFTER.toSeconds()).update();
	}

	/**
	 * 관리자 결정이 실행에 전달되는 도중 멈춘 청구를 같은 관리자가 다시 이어 가려고 DECIDING으로 선점한다. 대상은 결정이
	 * 기록된 FAILED이거나, DECIDING인 채 {@link #STALE_AFTER}보다 오래 멈춘 건이다. 동시에 두 번 불러도 한 번만 1을 돌려준다.
	 */
	public int claimDecisionForRetry(UUID id, String managerId) {
		return this.jdbc.sql("""
				update expense_claim set status = 'DECIDING', updated_at = now()
				where id = ? and decided_by = ? and decision_approved is not null
				  and (status = 'FAILED'
				       or (status = 'DECIDING' and updated_at < now() - make_interval(secs => ?)))
				""").params(id, managerId, STALE_AFTER.toSeconds()).update();
	}

	/** 해당 관리자가 승인해야 하는 승인 대기 청구를 오래된 순으로 돌려준다. */
	public List<ClaimRow> findPendingForManager(String managerId) {
		return this.jdbc.sql("""
				select c.id, c.session_id, c.employee_id, c.status, c.receipt_text, c.memo, c.reference_date,
				       c.extracted::text as extracted, c.verdict, c.reasons::text as reasons,
				       c.approval_question, c.decided_by, c.decision_comment, c.decision_approved,
				       c.review_notes::text as review_notes
				from expense_claim c join employee e on e.id = c.employee_id
				where c.status = ? and e.manager_id = ?
				order by c.created_at
				""").params(ClaimStatus.PENDING_APPROVAL.name(), managerId).query(this::mapRow).list();
	}

	/**
	 * 이 관리자가 결정했는데 실행에 전달되는 도중 실패(FAILED)했거나 처리 중(DECIDING)에 머문 청구를 오래된 순으로 돌려준다.
	 * 결정 값이 없는 V6 이전 결정은 재시도할 수 없으므로 빼고, DECIDING은 아직 처리 중일 수도 있어 그대로 보여 준다.
	 */
	public List<ClaimRow> findStuckDecisions(String managerId) {
		return this.jdbc.sql("""
				select id, session_id, employee_id, status, receipt_text, memo, reference_date,
				       extracted::text as extracted, verdict, reasons::text as reasons,
				       approval_question, decided_by, decision_comment, decision_approved,
				       review_notes::text as review_notes
				from expense_claim
				where decided_by = ? and decision_approved is not null and status in ('FAILED', 'DECIDING')
				order by updated_at
				""").param(managerId).query(this::mapRow).list();
	}

	/** 최근 신청 이력 한 건의 요약. */
	public List<RecentClaim> findRecent(String employeeId, LocalDate since) {
		return this.jdbc.sql("""
				select id, status, (extracted->>'amount')::numeric as amount, extracted->>'merchant' as merchant,
				       (extracted->>'spentAt')::timestamp as spent_at
				from expense_claim
				where employee_id = ? and reference_date >= ?
				order by created_at desc
				""")
			.params(employeeId, since)
			.query((rs, rowNum) -> new RecentClaim(rs.getObject("id", UUID.class),
					ClaimStatus.valueOf(rs.getString("status")), rs.getBigDecimal("amount"), rs.getString("merchant"),
					rs.getObject("spent_at", LocalDateTime.class)))
			.list();
	}

	/** 같은 직원의 진행 중이거나 승인된 청구 중 금액·가맹점이 같고 사용 시각이 구간 안에 있는 것의 id. */
	public List<UUID> findDuplicateCandidates(String employeeId, UUID excludeId, BigDecimal amount,
			String normalizedMerchant, LocalDateTime from, LocalDateTime to) {
		return this.jdbc.sql("""
				select id from expense_claim
				where employee_id = ? and id <> ?
				  and (status not in ('REJECTED', 'CANCELLED', 'FAILED')
				       or exists (select 1 from payment_request p where p.claim_id = expense_claim.id))
				  and (extracted->>'amount')::numeric = ?
				  and (extracted->>'spentAt')::timestamp between ? and ?
				  and lower(regexp_replace(extracted->>'merchant', '\\s', '', 'g')) = ?
				""")
			.params(employeeId, excludeId, amount, from, to, normalizedMerchant)
			.query((rs, rowNum) -> rs.getObject("id", UUID.class))
			.list();
	}

	private ClaimRow mapRow(ResultSet rs, int rowNum) throws SQLException {
		String extractedJson = rs.getString("extracted");
		String reasonsJson = rs.getString("reasons");
		String verdict = rs.getString("verdict");
		String notesJson = rs.getString("review_notes");
		return new ClaimRow(rs.getObject("id", UUID.class), rs.getString("session_id"), rs.getString("employee_id"),
				ClaimStatus.valueOf(rs.getString("status")), rs.getString("receipt_text"), rs.getString("memo"),
				rs.getObject("reference_date", LocalDate.class),
				(extractedJson != null) ? this.jsonMapper.readValue(extractedJson, ExtractedExpense.class) : null,
				(verdict != null) ? Verdict.valueOf(verdict) : null,
				(reasonsJson != null) ? this.jsonMapper.readValue(reasonsJson, REASONS) : List.of(),
				rs.getString("approval_question"), rs.getString("decided_by"), rs.getString("decision_comment"),
				rs.getObject("decision_approved", Boolean.class),
				(notesJson != null) ? this.jsonMapper.readValue(notesJson, PolicyNotes.class) : null);
	}

}
