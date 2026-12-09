package dev.pgkim.expense.eval;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.domain.Assessment;
import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.ExpenseCategory;
import dev.pgkim.expense.domain.ExpensePolicy;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.PolicyRepository;
import dev.pgkim.expense.policy.PolicyEvaluator;
import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 평가 데이터셋({@code /eval/receipts.jsonl})의 정답 라벨 검증. 기대 판정은 모델 출력을 보고 짐작해서 적는 값이 아니라
 * 규정 표, 카드 승인 값, 영수증 내용만으로 계산되어야 한다. 이 테스트는 케이스의 카드 승인 값과 기대 추출값을 결정적
 * {@link PolicyEvaluator}에 넣어 기대 판정과 일치하는지 확인한다. 모델을 호출하지 않으므로 CI에서 항상 돈다.
 */
@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class, TestClockConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
class EvalDatasetLabelTest {

	private static final LocalDate REFERENCE_DATE = LocalDate.of(2026, 12, 5);

	@Autowired
	PolicyRepository policyRepository;

	@Autowired
	PolicyEvaluator policyEvaluator;

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	void expectedVerdictMatchesPolicy(String id, EvalCase c) {
		EvalCase.Expected e = c.expected();
		ExpenseCategory category = (e.category() != null) ? ExpenseCategory.valueOf(e.category()) : null;
		LocalDateTime spentAt = (e.spentAt() != null) ? LocalDateTime.parse(e.spentAt()) : null;
		List<String> attendees = IntStream.rangeClosed(1, e.attendeesCount()).mapToObj((i) -> "참석자" + i).toList();
		ExtractedExpense extracted = new ExtractedExpense(e.amount(), e.currency(), spentAt, e.merchant(), category,
				attendees, null);
		ExpensePolicy policy = (category != null) ? this.policyRepository.findByCategory(category).orElse(null) : null;
		EvalCase.Card card = c.card();
		CardTransaction approval = new CardTransaction(UUID.randomUUID(), "LABEL-" + id, "alice", card.amount(),
				card.currency(), LocalDateTime.parse(card.approvedAt()), card.merchant());

		Assessment assessment = this.policyEvaluator.evaluate(approval, extracted, policy, REFERENCE_DATE);

		assertThat(assessment.verdict().name())
			.as("%s 기대 판정 %s, 실제 %s, 사유 %s", id, c.expectedVerdict(), assessment.verdict(), assessment.reasons())
			.isEqualTo(c.expectedVerdict());
	}

	@Test
	void idsAreUnique() throws IOException {
		List<EvalCase> cases = loadCases(JsonMapper.builder().build());
		Set<String> ids = new HashSet<>();
		List<String> duplicateIds = new ArrayList<>();
		for (EvalCase c : cases) {
			if (!ids.add(c.id())) {
				duplicateIds.add(c.id());
			}
		}
		assertThat(duplicateIds).as("중복된 id").isEmpty();
	}

	static Stream<Arguments> cases() throws IOException {
		return loadCases(JsonMapper.builder().build()).stream().map((c) -> Arguments.of(c.id(), c));
	}

	private static List<EvalCase> loadCases(JsonMapper mapper) throws IOException {
		try (InputStream in = EvalDatasetLabelTest.class.getResourceAsStream("/eval/receipts.jsonl")) {
			assertThat(in).as("/eval/receipts.jsonl").isNotNull();
			List<EvalCase> cases = new ArrayList<>();
			for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
				if (!line.isBlank()) {
					cases.add(mapper.readValue(line, EvalCase.class));
				}
			}
			return cases;
		}
	}

}
