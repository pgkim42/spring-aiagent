package dev.pgkim.expense.domain;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 카드 승인 내역 저장소. */
@Repository
public class CardTransactionRepository {

	private static final String COLUMNS = """
			select t.id, t.approval_no, t.employee_id, t.amount, t.currency, t.approved_at, t.merchant_name as merchant
			from card_transaction t
			""";

	/** 신청 목록에 보여 줄 최대 건수. */
	private static final int CLAIMABLE_LIMIT = 100;

	private final JdbcClient jdbc;

	public CardTransactionRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	/** 승인번호가 처음이면 저장하고 true를 돌려준다. 이미 있으면 아무것도 바꾸지 않고 false다. */
	public boolean insertIfAbsent(CardTransaction t) {
		return this.jdbc.sql("""
				insert into card_transaction (id, approval_no, employee_id, amount, currency, approved_at, merchant_name)
				values (?, ?, ?, ?, ?, ?, ?)
				on conflict (approval_no) do nothing
				""")
			.params(t.id(), t.approvalNo(), t.employeeId(), t.amount(), t.currency(), t.approvedAt(), t.merchant())
			.update() == 1;
	}

	public Optional<CardTransaction> findByApprovalNo(String approvalNo) {
		return this.jdbc.sql(COLUMNS + "where t.approval_no = ?")
			.param(approvalNo)
			.query(CardTransaction.class)
			.optional();
	}

	/** 이 직원의 카드 승인 건. 남의 승인 건이면 없는 것과 같다. */
	public Optional<CardTransaction> findOwned(UUID id, String employeeId) {
		return this.jdbc.sql(COLUMNS + "where t.id = ? and t.employee_id = ?")
			.params(id, employeeId)
			.query(CardTransaction.class)
			.optional();
	}

	/**
	 * 아직 신청할 수 있는 이 직원의 승인 건을 최근 순으로 돌려준다. 살아 있는 신청(정보 보완과 취소를 뺀 모든 상태)이 붙은 건은
	 * 뺀다. 이 조건은 V7의 유니크 인덱스 {@code uq_expense_claim_active_card}와 같다.
	 */
	public List<CardTransaction> findClaimable(String employeeId) {
		return this.jdbc.sql(COLUMNS + """
				where t.employee_id = ?
				  and not exists (select 1 from expense_claim c
				                  where c.card_transaction_id = t.id and c.status not in ('NEEDS_INFO', 'CANCELLED'))
				order by t.approved_at desc
				limit ?
				""")
			.params(employeeId, CLAIMABLE_LIMIT)
			.query(CardTransaction.class)
			.list();
	}

}
