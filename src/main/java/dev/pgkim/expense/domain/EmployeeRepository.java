package dev.pgkim.expense.domain;

import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 직원 조회. */
@Repository
public class EmployeeRepository {

	/** 직원 한 명. */
	public record Employee(String id, String name, String role, @Nullable String managerId) {
	}

	private final JdbcClient jdbc;

	public EmployeeRepository(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	public Optional<Employee> findById(String id) {
		return this.jdbc.sql("select id, name, role, manager_id from employee where id = ?")
			.param(id)
			.query(Employee.class)
			.optional();
	}

	public List<Employee> findAll() {
		return this.jdbc.sql("select id, name, role, manager_id from employee order by id")
			.query(Employee.class)
			.list();
	}

}
