package dev.pgkim.expense;

import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
class ExpenseAgentApplicationTests {

	@Test
	void contextLoads() {
	}

}
