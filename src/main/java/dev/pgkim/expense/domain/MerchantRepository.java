package dev.pgkim.expense.domain;

import java.util.Locale;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 가맹점 디렉터리 조회. 이름은 소문자화하고 공백을 모두 제거해 비교한다. */
@Repository
public class MerchantRepository {

	/** 디렉터리에 등록된 가맹점. */
	public record Merchant(String normalizedName, String displayName, ExpenseCategory category) {
	}

	private final JdbcClient jdbc;

	public MerchantRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public static String normalize(String name) {
		return name.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
	}

	public Optional<Merchant> findByName(String rawName) {
		return this.jdbc
			.sql("select normalized_name, display_name, category from merchant_directory where normalized_name = ?")
			.param(normalize(rawName))
			.query((rs, rowNum) -> new Merchant(rs.getString("normalized_name"), rs.getString("display_name"),
					ExpenseCategory.valueOf(rs.getString("category"))))
			.optional();
	}

}
