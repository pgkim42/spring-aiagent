package dev.pgkim.expense.eval;

import java.io.IOException;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import tools.jackson.databind.json.JsonMapper;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CORD 평가셋({@code /eval/cord-<분할>-receipts.jsonl}, test와 보류셋 validation)의 정답 라벨 검증. 생성 스크립트와 따로
 * 구현한 규칙으로 합계 표기를 다시 금액으로 바꿔 정답과 같은지, 그 표기가 영수증 텍스트에 실제로 있는지, 앱 입력 제한 안에 드는지
 * 확인한다. 모델과 DB를 쓰지 않는다.
 */
class CordDatasetTest {

	private static final Pattern GROUPED_OR_PLAIN = Pattern.compile("\\d{1,3}([.,]\\d{3})+|\\d+");

	/** {@code ClaimInput.receiptText}의 최대 길이. */
	private static final int MAX_RECEIPT_TEXT = 4000;

	@ParameterizedTest(name = "{0}")
	@MethodSource("cases")
	void labelIsGroundedInReceiptText(String id, CordCase c) {
		assertThat(c.receiptText()).as(id).isNotBlank().hasSizeLessThanOrEqualTo(MAX_RECEIPT_TEXT);
		assertThat(c.receiptText()).as("%s 합계 표기가 본문에 있어야 함", id).contains(c.rawTotal());
		assertThat(c.expectedAmount()).as(id).isPositive().isEqualByComparingTo(parse(c.rawTotal()));
		assertThat(c.id()).isEqualTo("cord-%s-%03d".formatted(c.source().split(), c.source().index()));
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("splits")
	void idsAreUniqueAndSourceIsPinned(String split) throws IOException {
		List<CordCase> cases = CordCase.load(JsonMapper.builder().build(), split);
		Set<String> ids = new HashSet<>();
		assertThat(cases).allSatisfy((c) -> assertThat(ids.add(c.id())).as("중복 id %s", c.id()).isTrue());
		assertThat(cases).extracting((c) -> c.source().split()).containsOnly(split);
		assertThat(cases).extracting((c) -> c.source().revision()).containsOnly(cases.getFirst().source().revision());
	}

	@Test
	void parseHandlesEveryTotalNotationInTheDataset() {
		assertThat(parse("60.000")).isEqualByComparingTo("60000");
		assertThat(parse("28,000")).isEqualByComparingTo("28000");
		assertThat(parse("91000")).isEqualByComparingTo("91000");
		assertThat(parse("Rp. 91,000")).isEqualByComparingTo("91000");
		assertThat(parse("Rp.118.000")).isEqualByComparingTo("118000");
		assertThat(parse("365000.00")).isEqualByComparingTo("365000");
		assertThat(parse("9.500,00")).isEqualByComparingTo("9500");
	}

	static Stream<Arguments> cases() throws IOException {
		JsonMapper mapper = JsonMapper.builder().build();
		Stream.Builder<Arguments> all = Stream.builder();
		for (String split : CordCase.SPLITS) {
			CordCase.load(mapper, split).forEach((c) -> all.add(Arguments.of(c.id(), c)));
		}
		return all.build();
	}

	static Stream<String> splits() {
		return CordCase.SPLITS.stream();
	}

	/** 'Rp' 접두어와 끝의 두 자리 소수를 떼고, 남은 점과 쉼표는 천 단위 구분자로 본다. */
	private static BigDecimal parse(String raw) {
		String value = raw.strip().replaceFirst("^Rp\\.?\\s*", "").replaceFirst("[.,]\\d{2}$", "");
		assertThat(value).as("알 수 없는 합계 표기 %s", raw).matches(GROUPED_OR_PLAIN);
		return new BigDecimal(value.replaceAll("[.,]", ""));
	}

}
