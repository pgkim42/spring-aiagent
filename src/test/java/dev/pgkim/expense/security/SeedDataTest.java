package dev.pgkim.expense.security;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** 인메모리 사용자와 V1 시드 employee 행이 서로 일치하는지 확인한다. */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
class SeedDataTest {

	@Autowired
	UserDetailsService users;

	@Autowired
	JdbcClient jdbc;

	@ParameterizedTest
	@CsvSource(nullValues = "null", value = {
			"alice, EMPLOYEE, bob",
			"carol, EMPLOYEE, bob",
			"bob, MANAGER, dave",
			"dave, MANAGER, null" })
	void userAndEmployeeRowAgree(String name, String role, String managerName) {
		UserDetails user = users.loadUserByUsername(name);
		assertThat(user.getUsername()).isEqualTo(name);

		boolean manager = user.getAuthorities().stream()
				.anyMatch(a -> a.getAuthority().equals("ROLE_MANAGER"));
		assertThat(manager).isEqualTo(role.equals("MANAGER"));

		String dbRole = jdbc.sql("select role from employee where id = :id")
				.param("id", name).query(String.class).single();
		assertThat(dbRole).isEqualTo(role);

		Optional<String> dbManager = jdbc.sql("select manager_id from employee where id = :id")
				.param("id", name).query(String.class).optional();
		assertThat(dbManager).isEqualTo(Optional.ofNullable(managerName));
	}

	@Test
	void exactlyFourEmployees() {
		assertThat(jdbc.sql("select count(*) from employee").query(Long.class).single()).isEqualTo(4L);
	}

}
