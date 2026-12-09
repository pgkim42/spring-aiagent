package dev.pgkim.expense.eval;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.claim.ClaimService;
import dev.pgkim.expense.domain.ExtractedExpense;
import tools.jackson.databind.json.JsonMapper;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 영수증(CORD v2) OCR 텍스트로 금액 추출을 평가하는 하네스. 라벨이 합계뿐이라 금액만 채점하고, 틀린 답은
 * 천 단위 구분자 오독, 본문의 다른 숫자 선택, 본문에 없는 숫자, 금액 없음, 실행 실패로 나눈다.
 * {@code ./gradlew llmTest --tests '*CordExtractionEvalLlmTest'}로 실행하고, {@code -Deval.cord.split=validation}(보류셋,
 * 기본값 test), {@code -Deval.cord.limit=N}(앞 N건만), {@code -Deval.cord.minAmountAccuracy=0.9}(기본값)을 지원한다.
 * 기본값은 구분자 규칙을 넣은 뒤 기준선(test 1.000, validation 0.990)보다 넉넉히 낮게 잡아, 모델 호출이 가끔 끊기는 실패는
 * 통과시키고 프롬프트나 변환이 크게 망가지면 실패하게 했다.
 */
@Tag("llm")
@Import({ TestcontainersConfiguration.class, TestClockConfiguration.class })
@SpringBootTest
class CordExtractionEvalLlmTest {

	private static final Path REPORT_ROOT = Path.of("build", "reports", "llm-eval-cord");

	private static final Pattern NUMBER = Pattern.compile("\\d[\\d.,]*\\d|\\d");

	private static final String CORD_APPROVED_AT = "2026-12-04T12:00";

	@Autowired
	ClaimService claimService;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper jsonMapper;

	@Test
	void evaluate() throws IOException {
		String split = System.getProperty("eval.cord.split", "test");
		List<CordCase> all = CordCase.load(this.jsonMapper, split);
		List<CordCase> cases = all.subList(0, Math.min(all.size(), Integer.getInteger("eval.cord.limit", all.size())));
		double minAmountAccuracy = Double.parseDouble(System.getProperty("eval.cord.minAmountAccuracy", "0.9"));

		EvalSubmitter submitter = new EvalSubmitter(this.claimService, this.jdbc);
		List<CordResult> results = new ArrayList<>();
		for (CordCase c : cases) {
			// CORD는 인도네시아 영수증이라 카드 승인 통화는 루피아다. 라벨이 합계뿐이라 승인 시각과 가맹점은 고정값을 쓴다.
			EvalSubmitter.Submission s = submitter.submit(
					new EvalCase.Card(c.expectedAmount(), "IDR", CORD_APPROVED_AT, "CORD-" + c.id()), c.receiptText(),
					null);
			ExtractedExpense actual = s.extracted();
			BigDecimal amount = (actual != null) ? actual.amount() : null;
			AmountOutcome kind = (s.view() == null) ? AmountOutcome.RUN_FAILED : classify(c, amount);
			results.add(new CordResult(c.id(), c.tags(), s.status(), s.failure(), c.rawTotal(), c.expectedAmount(),
					amount, (actual != null) ? actual.currency() : null, kind, s.latencyMs(), s.promptTokens(),
					s.completionTokens()));
		}

		Path reportDir = REPORT_ROOT.resolve(split);
		Files.createDirectories(reportDir);
		Files.writeString(reportDir.resolve("results.json"),
				this.jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(results), StandardCharsets.UTF_8);
		Files.writeString(reportDir.resolve("summary.md"), summary(split, results), StandardCharsets.UTF_8);

		double amountAccuracy = ratio(results, (r) -> r.kind() == AmountOutcome.CORRECT);
		assertThat(amountAccuracy).as("CORD 금액 정확도 %.3f 가 기준 %.3f 미만", amountAccuracy, minAmountAccuracy)
			.isGreaterThanOrEqualTo(minAmountAccuracy);
	}

	static AmountOutcome classify(CordCase c, @Nullable BigDecimal actual) {
		if (actual == null) {
			return AmountOutcome.MISSING;
		}
		BigDecimal expected = c.expectedAmount();
		if (expected.compareTo(actual) == 0) {
			return AmountOutcome.CORRECT;
		}
		for (BigDecimal scale : List.of(BigDecimal.valueOf(100), BigDecimal.valueOf(1000))) {
			if (expected.compareTo(actual.multiply(scale)) == 0 || actual.compareTo(expected.multiply(scale)) == 0) {
				return AmountOutcome.SEPARATOR_MISREAD;
			}
		}
		return numbersIn(c.receiptText()).stream().anyMatch((n) -> n.compareTo(actual) == 0)
				? AmountOutcome.OTHER_FIGURE : AmountOutcome.NOT_IN_RECEIPT;
	}

	/** 본문의 숫자 토큰을 데이터셋과 같은 규칙(끝의 두 자리 소수는 버리고, 점과 쉼표는 천 단위)으로 읽는다. */
	private static List<BigDecimal> numbersIn(String text) {
		List<BigDecimal> numbers = new ArrayList<>();
		Matcher m = NUMBER.matcher(text);
		while (m.find()) {
			numbers.add(new BigDecimal(m.group().replaceFirst("[.,]\\d{2}$", "").replaceAll("[.,]", "")));
		}
		return numbers;
	}

	private static String summary(String split, List<CordResult> results) {
		StringBuilder sb = new StringBuilder();
		sb.append("# CORD 실제 영수증 금액 추출 평가\n\n");
		sb.append("- 케이스 %d건, 1회 실행 (기준일 2026-12-05)\n".formatted(results.size()));
		sb.append("- 실행 모델: `%s`\n".formatted(System.getenv().getOrDefault("EXPENSE_AGENT_MODEL", "(기본값)")));
		sb.append("- 데이터: CORD v2 %s 분할 (NAVER Clova, CC BY 4.0, ".formatted(split)
				+ "https://huggingface.co/datasets/naver-clova-ix/cord-v2). 인도네시아 영수증이라 금액 단위는 루피아다.\n\n");

		sb.append("## 지표\n\n| 지표 | 값 |\n|---|---|\n");
		sb.append("| 금액 정확도 | %.3f |\n".formatted(ratio(results, (r) -> r.kind() == AmountOutcome.CORRECT)));
		for (AmountOutcome kind : AmountOutcome.values()) {
			if (kind != AmountOutcome.CORRECT) {
				sb.append("| %s 비율 | %.3f |\n".formatted(kind.label, ratio(results, (r) -> r.kind() == kind)));
			}
		}
		sb.append("| 케이스당 지연(ms) | %.0f |\n".formatted(avg(results, CordResult::latencyMs)));
		sb.append("| 케이스당 prompt 토큰 | %.0f |\n".formatted(avg(results, CordResult::promptTokens)));
		sb.append("| 케이스당 completion 토큰 | %.0f |\n".formatted(avg(results, CordResult::completionTokens)));

		sb.append("\n## 합계 표기 유형별 금액 정확도\n\n| 표기 | 정확도 | 건수 |\n|---|---|---|\n");
		Map<String, List<CordResult>> byTag = new TreeMap<>();
		results.forEach((r) -> r.tags().forEach((t) -> byTag.computeIfAbsent(t, (k) -> new ArrayList<>()).add(r)));
		byTag.forEach((tag, rs) -> sb.append("| %s | %.3f | %d |\n".formatted(tag,
				ratio(rs, (r) -> r.kind() == AmountOutcome.CORRECT), rs.size())));

		sb.append("\n## 추출된 통화\n\n");
		appendCounts(sb, results, (r) -> Objects.toString(r.actualCurrency(), "null"));
		sb.append("\n## 청구 상태\n\n");
		appendCounts(sb, results, CordResult::status);
		sb.append("\n## 실행 실패 원인\n\n");
		appendCounts(sb, results.stream().filter((r) -> r.failure() != null).toList(), CordResult::failure);

		sb.append("\n## 틀린 케이스\n\n");
		List<CordResult> wrong = results.stream().filter((r) -> r.kind() != AmountOutcome.CORRECT).toList();
		if (wrong.isEmpty()) {
			sb.append("없음\n");
		}
		for (CordResult r : wrong) {
			sb.append("- **%s** %s: 표기 `%s`, 기대 %s, 실제 %s %s%s\n".formatted(r.id(), r.kind().label, r.rawTotal(),
					r.expectedAmount().toPlainString(),
					(r.actualAmount() != null) ? r.actualAmount().toPlainString() : "null", r.actualCurrency(),
					(r.failure() != null) ? " (" + r.failure() + ")" : ""));
		}
		return sb.toString();
	}

	private static void appendCounts(StringBuilder sb, List<CordResult> results, Function<CordResult, String> key) {
		Map<String, Long> counts = results.stream().collect(Collectors.groupingBy(key, TreeMap::new, Collectors.counting()));
		sb.append("| 값 | 건수 |\n|---|---|\n");
		counts.forEach((k, n) -> sb.append("| %s | %d |\n".formatted(k, n)));
	}

	private static double ratio(List<CordResult> rs, Predicate<CordResult> ok) {
		return rs.isEmpty() ? 0 : rs.stream().filter(ok).count() / (double) rs.size();
	}

	private static double avg(List<CordResult> rs, Function<CordResult, Long> f) {
		return rs.stream().mapToLong(f::apply).average().orElse(0);
	}

	/** 금액 추출 결과의 분류. */
	enum AmountOutcome {

		CORRECT("정답"), SEPARATOR_MISREAD("구분자 오독(100배, 1000배 차이)"), OTHER_FIGURE("본문의 다른 숫자 선택"),
		NOT_IN_RECEIPT("본문에 없는 숫자"), MISSING("금액 없음"), RUN_FAILED("실행 실패(FAILED)");

		final String label;

		AmountOutcome(String label) {
			this.label = label;
		}

	}

	/** 케이스 한 건의 결과. results.json에 그대로 쓴다. */
	record CordResult(String id, List<String> tags, String status, @Nullable String failure, String rawTotal,
			BigDecimal expectedAmount, @Nullable BigDecimal actualAmount, @Nullable String actualCurrency,
			AmountOutcome kind, long latencyMs, long promptTokens, long completionTokens) {
	}

}
