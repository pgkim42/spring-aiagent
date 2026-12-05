package dev.pgkim.expense.domain;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 카테고리별 경비 정책 조회. */
@Repository
public class PolicyRepository {

	private final JdbcClient jdbc;

	public PolicyRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public Optional<ExpensePolicy> findByCategory(ExpenseCategory category) {
		return this.jdbc.sql("""
				select category, per_item_limit_krw, requires_attendees, allowed_on_weekend,
				       allowed_late_night, submit_within_days
				from expense_policy where category = ?
				""")
			.param(category.name())
			.query((rs, rowNum) -> new ExpensePolicy(ExpenseCategory.valueOf(rs.getString("category")),
					rs.getBigDecimal("per_item_limit_krw"), rs.getBoolean("requires_attendees"),
					rs.getBoolean("allowed_on_weekend"), rs.getBoolean("allowed_late_night"),
					rs.getInt("submit_within_days")))
			.optional();
	}

}
