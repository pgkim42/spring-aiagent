package dev.pgkim.expense.eval;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.DoubleSummaryStatistics;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import dev.pgkim.expense.TestClockConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;
import dev.pgkim.expense.agent.ClaimAgentFactory;
import dev.pgkim.expense.claim.ClaimService;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.observability.AuditTrailFeature;
import tools.jackson.databind.json.JsonMapper;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import static dev.pgkim.expense.eval.EvalStats.avg;
import static dev.pgkim.expense.eval.EvalStats.ratio;
import static dev.pgkim.expense.eval.EvalStats.row;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 영수증(CORD v2) OCR 텍스트로 금액과 통화 추출을 평가하는 하네스. 라벨이 합계뿐이라 금액만 정답과 비교하고, 틀린 답은
 * 천 단위 구분자 오독, 본문의 다른 숫자 선택, 본문에 없는 숫자, 금액 없음, 실행 실패로 나눈다. 통화는 모두 루피아(IDR)이므로
 * IDR, 읽지 않음(null), 다른 통화로 나눈다. 다른 통화로 읽으면 카드와 맞지 않아 팀장에게 거짓 대사 불일치 사유가 붙는다.
 * <p>
 * {@code ./gradlew llmTest --tests '*CordExtractionEvalLlmTest'}로 실행하고, {@code -Deval.cord.split=validation}(보류셋,
 * 기본값 test), {@code -Deval.repeat=N}(반복 횟수, 한국어 평가와 같은 속성), {@code -Deval.cord.tags=dot-thousands}(쉼표로
 * 구분한 태그 중 하나라도 붙은 케이스만), {@code -Deval.cord.limit=N}(앞 N건만), {@code -Deval.cord.minAmountAccuracy=0.9}
 * (기본값)를 지원한다. 기준은 반복 회차 평균 금액 정확도다. 기본값은 구분자 규칙을 넣은 뒤 기준선보다 넉넉히 낮게 잡아, 모델 호출이
 * 가끔 끊기는 실패는 통과시키고 프롬프트나 변환이 크게 망가지면 실패하게 했다.
 */
@Tag("llm")
@Import({ TestcontainersConfiguration.class, TestClockConfiguration.class })
@SpringBootTest
class CordExtractionEvalLlmTest {

	private static final Path REPORT_ROOT = Path.of("build", "reports", "llm-eval-cord");

	private static final Pattern NUMBER = Pattern.compile("\\d[\\d.,]*\\d|\\d");

	private static final String CORD_APPROVED_AT = "2026-12-04T12:00";

	private static final String CORD_CURRENCY = "IDR";

	/** 영수증에 루피아가 적혀 있다는 표시. 대부분의 CORD 영수증에는 숫자만 있다. */
	private static final Pattern CURRENCY_MARKER = Pattern.compile("\\bRp\\.?|\\bIDR\\b", Pattern.CASE_INSENSITIVE);

	@Autowired
	ClaimService claimService;

	@Autowired
	JdbcClient jdbc;

	@Autowired
	JsonMapper jsonMapper;

	@Autowired
	AuditTrailFeature auditTrail;

	@Autowired
	ClaimAgentFactory agentFactory;

	@Test
	void evaluate() throws IOException {
		String split = System.getProperty("eval.cord.split", "test");
		List<String> tags = Arrays.stream(System.getProperty("eval.cord.tags", "").split(","))
			.map(String::trim)
			.filter((t) -> !t.isEmpty())
			.toList();
		List<CordCase> all = CordCase.load(this.jsonMapper, split)
			.stream()
			.filter((c) -> tags.isEmpty() || c.tags().stream().anyMatch(tags::contains))
			.toList();
		List<CordCase> cases = all.subList(0, Math.min(all.size(), Integer.getInteger("eval.cord.limit", all.size())));
		int repeat = Math.max(1, Integer.getInteger("eval.repeat", 1));
		double minAmountAccuracy = Double.parseDouble(System.getProperty("eval.cord.minAmountAccuracy", "0.9"));

		EvalSubmitter submitter = new EvalSubmitter(this.claimService, this.jdbc, this.auditTrail);
		List<CordResult> results = new ArrayList<>();
		for (int r = 1; r <= repeat; r++) {
			for (CordCase c : cases) {
				results.add(run(submitter, r, c));
			}
		}

		Path reportDir = REPORT_ROOT.resolve(tags.isEmpty() ? split : split + "-" + String.join("+", tags));
		Files.createDirectories(reportDir);
		Files.writeString(reportDir.resolve("results.json"),
				this.jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(results), StandardCharsets.UTF_8);
		Files.writeString(reportDir.resolve("summary.md"),
				summary(split, tags, cases.size(), repeat, this.agentFactory.extractPromptVersion(), results),
				StandardCharsets.UTF_8);

		double amountAccuracy = perRepeat(results, (rs) -> ratio(rs, CordResult::amountOk)).getAverage();
		assertThat(amountAccuracy).as("CORD 금액 정확도 %.3f 가 기준 %.3f 미만", amountAccuracy, minAmountAccuracy)
			.isGreaterThanOrEqualTo(minAmountAccuracy);
	}

	private static CordResult run(EvalSubmitter submitter, int repeat, CordCase c) {
		// CORD는 인도네시아 영수증이라 카드 승인 통화는 루피아다. 라벨이 합계뿐이라 승인 시각과 가맹점은 고정값을 쓴다.
		EvalSubmitter.Submission s = submitter.submit(
				new EvalCase.Card(c.expectedAmount(), CORD_CURRENCY, CORD_APPROVED_AT, "CORD-" + c.id()),
				c.receiptText(), null);
		ExtractedExpense actual = s.extracted();
		BigDecimal amount = (actual != null) ? actual.amount() : null;
		String currency = (actual != null) ? actual.currency() : null;
		boolean ran = s.view() != null;
		return new CordResult(repeat, c.id(), c.tags(), s.status(), s.failure(), c.rawTotal(), c.expectedAmount(),
				CURRENCY_MARKER.matcher(c.receiptText()).find(), amount, currency,
				ran ? classify(c, amount) : AmountOutcome.RUN_FAILED,
				ran ? classifyCurrency(currency) : null, s.latencyMs(), s.extractPromptTokens(),
				s.extractCompletionTokens(), s.reviewTokens());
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

	/** 읽지 않은 통화는 판정 규칙이 대사하지 않는다. 다른 통화로 읽어야만 카드와 어긋난다. */
	static CurrencyOutcome classifyCurrency(@Nullable String actual) {
		if (actual == null) {
			return CurrencyOutcome.UNREAD;
		}
		return CORD_CURRENCY.equals(actual) ? CurrencyOutcome.CORRECT : CurrencyOutcome.OTHER;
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

	private static String summary(String split, List<String> tags, int caseCount, int repeat, String promptVersion,
			List<CordResult> results) {
		StringBuilder sb = new StringBuilder();
		sb.append("# CORD 실제 영수증 금액 추출 평가\n\n");
		sb.append("- 케이스 %d건 × 반복 %d회 (기준일 2026-12-05)%s\n".formatted(caseCount, repeat,
				tags.isEmpty() ? "" : ", 태그 " + String.join(", ", tags) + "만"));
		sb.append("- 실행 모델: `%s`\n".formatted(System.getenv().getOrDefault("EXPENSE_AGENT_MODEL", "(기본값)")));
		sb.append("- 추출 프롬프트 버전: `%s`\n".formatted(promptVersion));
		sb.append("- 데이터: CORD v2 %s 분할 (NAVER Clova, CC BY 4.0, ".formatted(split)
				+ "https://huggingface.co/datasets/naver-clova-ix/cord-v2). 인도네시아 영수증이라 금액 단위는 루피아다.\n\n");

		sb.append("## 지표 (반복 회차별 평균, 최소, 최대)\n\n| 지표 | 평균 | 최소 | 최대 |\n|---|---|---|---|\n");
		row(sb, "금액 정확도", perRepeat(results, (rs) -> ratio(rs, CordResult::amountOk)), true);
		for (AmountOutcome kind : AmountOutcome.values()) {
			if (kind != AmountOutcome.CORRECT) {
				row(sb, kind.label + " 비율", perRepeat(results, (rs) -> ratio(rs, (r) -> r.kind() == kind)), true);
			}
		}
		for (CurrencyOutcome kind : CurrencyOutcome.values()) {
			row(sb, "통화 " + kind.label + " 비율",
					perRepeat(results, (rs) -> ratio(rs, (r) -> r.currencyKind() == kind)), true);
		}
		// 통화 표시가 없는 영수증은 null이 맞는 답이다. 표시가 있는데 IDR로 읽지 못하면 규칙이 지나치게 조심스러워진 것이다.
		List<CordResult> marked = results.stream().filter(CordResult::currencyMarked).toList();
		row(sb, "통화 표시(Rp, IDR)가 있는 영수증의 IDR 비율 (%d건)".formatted(marked.size() / repeat),
				perRepeat(marked, (rs) -> ratio(rs, (r) -> r.currencyKind() == CurrencyOutcome.CORRECT)), true);
		row(sb, "케이스당 지연(ms)", perRepeat(results, (rs) -> avg(rs, CordResult::latencyMs)), false);
		row(sb, "케이스당 추출 prompt 토큰", perRepeat(results, (rs) -> avg(rs, CordResult::extractPromptTokens)), false);
		row(sb, "케이스당 추출 completion 토큰", perRepeat(results, (rs) -> avg(rs, CordResult::extractCompletionTokens)),
				false);
		row(sb, "케이스당 정책 검토 토큰(승인 대기 건만 발생)", perRepeat(results, (rs) -> avg(rs, CordResult::reviewTokens)),
				false);

		sb.append("\n## 합계 표기 유형별 금액 정확도 (전체 회차 합산)\n\n| 표기 | 정확도 | 건수 |\n|---|---|---|\n");
		Map<String, List<CordResult>> byTag = new TreeMap<>();
		results.forEach((r) -> r.tags().forEach((t) -> byTag.computeIfAbsent(t, (k) -> new ArrayList<>()).add(r)));
		byTag.forEach((tag, rs) -> sb.append("| %s | %.3f | %d |\n".formatted(tag, ratio(rs, CordResult::amountOk),
				rs.size())));

		sb.append("\n## 추출된 통화 (전체 회차 합산)\n\n");
		appendCounts(sb, results, (r) -> Objects.toString(r.actualCurrency(), "null"));
		sb.append("\n## 청구 상태 (전체 회차 합산)\n\n");
		appendCounts(sb, results, CordResult::status);
		sb.append("\n## 실행 실패 원인\n\n");
		appendCounts(sb, results.stream().filter((r) -> r.failure() != null).toList(), CordResult::failure);

		sb.append("\n## 반복마다 결과가 달라진 케이스\n\n");
		Map<String, List<CordResult>> byCase = results.stream()
			.collect(Collectors.groupingBy(CordResult::id, TreeMap::new, Collectors.toList()));
		List<String> unstable = byCase.entrySet()
			.stream()
			.filter((e) -> e.getValue().stream().map(CordResult::kind).distinct().count() > 1
					|| e.getValue().stream().map(CordResult::currencyKind).distinct().count() > 1)
			.map((e) -> "- **%s** 금액 %s, 통화 %s\n".formatted(e.getKey(),
					e.getValue().stream().map((r) -> r.kind().label).toList(),
					e.getValue().stream().map((r) -> Objects.toString(r.actualCurrency(), "null")).toList()))
			.toList();
		sb.append((repeat == 1) ? "반복 1회라 비교할 수 없음\n" : unstable.isEmpty() ? "없음\n" : String.join("", unstable));

		sb.append("\n## 금액이 틀린 케이스\n\n");
		List<CordResult> wrong = results.stream().filter((r) -> !r.amountOk()).toList();
		if (wrong.isEmpty()) {
			sb.append("없음\n");
		}
		for (CordResult r : wrong) {
			sb.append("- **%s** (반복 %d) %s: 표기 `%s`, 기대 %s, 실제 %s %s%s\n".formatted(r.id(), r.repeat(),
					r.kind().label, r.rawTotal(), r.expectedAmount().toPlainString(),
					(r.actualAmount() != null) ? r.actualAmount().toPlainString() : "null", r.actualCurrency(),
					(r.failure() != null) ? " (" + r.failure() + ")" : ""));
		}
		return sb.toString();
	}

	private static DoubleSummaryStatistics perRepeat(List<CordResult> results, ToDoubleFunction<List<CordResult>> f) {
		return EvalStats.perRepeat(results, CordResult::repeat, f);
	}

	private static void appendCounts(StringBuilder sb, List<CordResult> results, Function<CordResult, String> key) {
		Map<String, Long> counts = results.stream().collect(Collectors.groupingBy(key, TreeMap::new, Collectors.counting()));
		sb.append("| 값 | 건수 |\n|---|---|\n");
		counts.forEach((k, n) -> sb.append("| %s | %d |\n".formatted(k, n)));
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

	/** 통화 추출 결과의 분류. 실행이 실패한 케이스는 분류하지 않는다(null). */
	enum CurrencyOutcome {

		CORRECT("IDR"), UNREAD("읽지 않음(null, 대사 생략)"), OTHER("다른 통화(거짓 대사 불일치)");

		final String label;

		CurrencyOutcome(String label) {
			this.label = label;
		}

	}

	/** 케이스 한 건을 한 번 실행한 결과. results.json에 그대로 쓴다. */
	record CordResult(int repeat, String id, List<String> tags, String status, @Nullable String failure,
			String rawTotal, BigDecimal expectedAmount, boolean currencyMarked, @Nullable BigDecimal actualAmount,
			@Nullable String actualCurrency, AmountOutcome kind, @Nullable CurrencyOutcome currencyKind, long latencyMs,
			long extractPromptTokens, long extractCompletionTokens, long reviewTokens) {

		boolean amountOk() {
			return this.kind == AmountOutcome.CORRECT;
		}

	}

}
