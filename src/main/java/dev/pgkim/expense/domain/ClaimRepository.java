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

import dev.pgkim.expense.agent.ClaimRequest;
import dev.pgkim.expense.agent.review.PolicyNotes;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 경비 청구 저장소. JSON 컬럼은 Jackson으로 직렬화한다. */
@Repository
public class ClaimRepository {

	/**
	 * 청구 한 건의 저장 상태. {@code card}는 V7 이전 신청이면 null이다. {@code decisionApproved}는 관리자의 승인(true)/반려(false)이며
	 * 결정 전이거나 V6 이전 결정이면 null이다. {@code extractPromptVersion}은 추출 전이거나 V8 이전 추출이면 null이다.
	 */
	public record ClaimRow(UUID id, String sessionId, String employeeId, ClaimStatus status,
			@Nullable CardTransaction card, String receiptText, @Nullable String memo, LocalDate referenceDate,
			@Nullable ExtractedExpense extracted,
			@Nullable Verdict verdict, List<Reason> reasons, @Nullable String approvalQuestion,
			@Nullable String decidedBy, @Nullable String decisionComment, @Nullable Boolean decisionApproved,
			@Nullable PolicyNotes reviewNotes, @Nullable String extractPromptVersion) {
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

	/** {@link ClaimRow} 한 줄을 읽는 select와 from. 호출하는 쪽이 where 이하를 붙인다. */
	private static final String SELECT_ROW = """
			select c.id, c.session_id, c.employee_id, c.status, c.receipt_text, c.memo, c.reference_date,
			       c.extracted::text as extracted, c.verdict, c.reasons::text as reasons,
			       c.approval_question, c.decided_by, c.decision_comment, c.decision_approved,
			       c.review_notes::text as review_notes, c.extract_prompt_version,
			       t.id as card_id, t.approval_no as card_approval_no, t.amount as card_amount,
			       t.currency as card_currency, t.approved_at as card_approved_at, t.merchant_name as card_merchant
			from expense_claim c left join card_transaction t on t.id = c.card_transaction_id
			""";

	private final JdbcClient jdbc;

	private final JsonMapper jsonMapper;

	public ClaimRepository(JdbcClient jdbc, JsonMapper jsonMapper) {
		this.jdbc = jdbc;
		this.jsonMapper = jsonMapper;
	}

	/**
	 * 접수한 청구를 저장한다. 신청자는 카드 승인 건의 주인이다. 같은 카드 승인 건에 살아 있는 신청이 이미 있으면 V7의 유니크
	 * 인덱스 때문에 {@link org.springframework.dao.DuplicateKeyException}이 난다.
	 */
	public void insert(String sessionId, ClaimRequest request) {
		this.jdbc.sql("""
				insert into expense_claim (id, session_id, employee_id, card_transaction_id, status, receipt_text, memo,
				                           reference_date)
				values (?, ?, ?, ?, ?, ?, ?, ?)
				""")
			.params(request.claimId(), sessionId, request.card().employeeId(), request.card().id(),
					ClaimStatus.RECEIVED.name(), request.receiptText(), request.memo(), request.referenceDate())
			.update();
	}

	public Optional<ClaimRow> findById(UUID id) {
		return this.jdbc.sql(SELECT_ROW + "where c.id = ?").param(id).query(this::mapRow).optional();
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

	public void saveExtractPromptVersion(UUID id, String version) {
		this.jdbc.sql("update expense_claim set extract_prompt_version = ?, updated_at = now() where id = ?")
			.params(version, id)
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
		return this.jdbc.sql(SELECT_ROW + """
				join employee e on e.id = c.employee_id
				where c.status = ? and e.manager_id = ?
				order by c.created_at
				""").params(ClaimStatus.PENDING_APPROVAL.name(), managerId).query(this::mapRow).list();
	}

	/**
	 * 이 관리자가 결정했는데 실행에 전달되는 도중 실패(FAILED)했거나 처리 중(DECIDING)에 머문 청구를 오래된 순으로 돌려준다.
	 * 결정 값이 없는 V6 이전 결정은 재시도할 수 없으므로 빼고, DECIDING은 아직 처리 중일 수도 있어 그대로 보여 준다.
	 */
	public List<ClaimRow> findStuckDecisions(String managerId) {
		return this.jdbc.sql(SELECT_ROW + """
				where c.decided_by = ? and c.decision_approved is not null and c.status in ('FAILED', 'DECIDING')
				order by c.updated_at
				""").param(managerId).query(this::mapRow).list();
	}

	/** 최근 신청 요약. 카드 승인 값이 없는 V7 이전 신청은 영수증에서 읽은 값을 보여 준다. */
	public List<RecentClaim> findRecent(String employeeId, LocalDate since) {
		return queryRecent("", employeeId, since);
	}

	/** 추출 모델에는 현재 신청과 같은 카드 승인 건에 묶인 이전 신청을 보여 주지 않는다. */
	public List<RecentClaim> findRecentForExtraction(String employeeId, LocalDate since, UUID currentClaimId) {
		return queryRecent("""
				  and c.id <> ?
				  and not exists (select 1 from expense_claim cur
				                  where cur.id = ? and cur.card_transaction_id = c.card_transaction_id)
				""", employeeId, since, currentClaimId, currentClaimId);
	}

	private List<RecentClaim> queryRecent(String filter, Object... params) {
		return this.jdbc.sql("""
				select c.id, c.status, coalesce(t.amount, (c.extracted->>'amount')::numeric) as amount,
				       coalesce(t.merchant_name, c.extracted->>'merchant') as merchant,
				       coalesce(t.approved_at, (c.extracted->>'spentAt')::timestamp) as spent_at
				from expense_claim c left join card_transaction t on t.id = c.card_transaction_id
				where c.employee_id = ? and c.reference_date >= ?
				""" + filter + "order by c.created_at desc")
			.params(params)
			.query((rs, rowNum) -> new RecentClaim(rs.getObject("id", UUID.class),
					ClaimStatus.valueOf(rs.getString("status")), rs.getBigDecimal("amount"), rs.getString("merchant"),
					rs.getObject("spent_at", LocalDateTime.class)))
			.list();
	}

	private ClaimRow mapRow(ResultSet rs, int rowNum) throws SQLException {
		String extractedJson = rs.getString("extracted");
		String reasonsJson = rs.getString("reasons");
		String verdict = rs.getString("verdict");
		String notesJson = rs.getString("review_notes");
		String employeeId = rs.getString("employee_id");
		UUID cardId = rs.getObject("card_id", UUID.class);
		CardTransaction card = (cardId != null) ? new CardTransaction(cardId, rs.getString("card_approval_no"),
				employeeId, rs.getBigDecimal("card_amount"), rs.getString("card_currency"),
				rs.getObject("card_approved_at", LocalDateTime.class), rs.getString("card_merchant")) : null;
		return new ClaimRow(rs.getObject("id", UUID.class), rs.getString("session_id"), employeeId,
				ClaimStatus.valueOf(rs.getString("status")), card, rs.getString("receipt_text"), rs.getString("memo"),
				rs.getObject("reference_date", LocalDate.class),
				(extractedJson != null) ? this.jsonMapper.readValue(extractedJson, ExtractedExpense.class) : null,
				(verdict != null) ? Verdict.valueOf(verdict) : null,
				(reasonsJson != null) ? this.jsonMapper.readValue(reasonsJson, REASONS) : List.of(),
				rs.getString("approval_question"), rs.getString("decided_by"), rs.getString("decision_comment"),
				rs.getObject("decision_approved", Boolean.class),
				(notesJson != null) ? this.jsonMapper.readValue(notesJson, PolicyNotes.class) : null,
				rs.getString("extract_prompt_version"));
	}

}
