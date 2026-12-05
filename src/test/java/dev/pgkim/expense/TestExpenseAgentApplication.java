package dev.pgkim.expense;

import org.springframework.boot.SpringApplication;

public class TestExpenseAgentApplication {

	public static void main(String[] args) {
		SpringApplication.from(ExpenseAgentApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
