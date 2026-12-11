package dev.pgkim.expense.eval;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.json.JsonMapper;

/**
 * cord-&lt;분할&gt;-receipts.jsonl 한 줄. CORD v2(NAVER Clova, CC BY 4.0)의 실제 인도네시아 영수증 OCR 텍스트와 사람이 붙인 합계 라벨이다.
 * 라벨은 합계 금액뿐이라 가맹점, 일시, 카테고리, 판정은 평가하지 않는다. {@code scripts/build-cord-eval.py}가 만든다.
 *
 * @param rawTotal 영수증에 찍힌 합계 표기 그대로(예: {@code Rp. 91,000})
 * @param expectedAmount rawTotal을 정수 루피아로 바꾼 정답
 * @param tags 합계 표기 유형(dot-thousands, comma-thousands, no-separator, rp-prefix, decimal-cents)
 */
record CordCase(String id, Source source, String receiptText, String rawTotal, BigDecimal expectedAmount,
		List<String> tags) {

	/**
	 * 평가와 개선에 쓰는 test 분할과, 개선하는 동안 보지 않는 보류셋 validation 분할. validation은 구분자 규칙을 넣을 때 한 번
	 * 보았으므로, 통화 규칙부터는 train 분할의 앞 100행(합계 라벨이 있는 98건)을 새 보류셋으로 쓴다.
	 */
	static final List<String> SPLITS = List.of("test", "validation", "train");

	static List<CordCase> load(JsonMapper mapper, String split) throws IOException {
		String resource = "/eval/cord-%s-receipts.jsonl".formatted(split);
		try (InputStream in = CordCase.class.getResourceAsStream(resource)) {
			if (in == null) {
				throw new IOException(resource + " 없음");
			}
			List<CordCase> cases = new ArrayList<>();
			for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
				if (!line.isBlank()) {
					cases.add(mapper.readValue(line, CordCase.class));
				}
			}
			return cases;
		}
	}

	record Source(String dataset, String revision, String split, int index) {
	}

}
