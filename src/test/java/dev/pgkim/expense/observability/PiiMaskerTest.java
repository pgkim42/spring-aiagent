package dev.pgkim.expense.observability;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PiiMaskerTest {

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = {
			"카드 1234-5678-9012-3456 결제|카드 ****-****-****-3456 결제",
			"카드 1234 5678 9012 3456 결제|카드 ****-****-****-3456 결제",
			"카드 1234567890123456 결제|카드 ****-****-****-3456 결제",
			"Amex 3782-822463-10005 결제|Amex ****-****-****-0005 결제",
			"주민 900101-1234567 확인|주민 ******-******* 확인",
			"주민 900101 1234567 확인|주민 ******-******* 확인",
			"주민 9001011234567 확인|주민 ******-******* 확인",
			"연락 010-1234-5678 요청|연락 010-****-**** 요청",
			"연락 01012345678 요청|연락 010-****-**** 요청",
			"연락 010 1234 5678 요청|연락 010-****-**** 요청",
			"연락 010.1234.5678 요청|연락 010-****-**** 요청",
			"카드 1234.5678.9012.3456 결제|카드 ****-****-****-3456 결제",
			"메일 alice.kim@corp.co.kr 회신|메일 ***@corp.co.kr 회신",
			"메일 01012345678@corp.com 회신|메일 ***@corp.com 회신" })
	void masksPii(String input, String expected) {
		assertThat(PiiMasker.mask(input)).isEqualTo(expected);
	}

	@ParameterizedTest
	@ValueSource(strings = { "12,000원", "2026-12-04 08:10", "2026.12.04 08:10", "주문번호 12345", "승인번호 12345678",
			"사업자 123-45-67890", "합계 1.234.000원" })
	void keepsOrdinaryNumbers(String input) {
		assertThat(PiiMasker.mask(input)).isEqualTo(input);
	}

	@Test
	void nullStaysNull() {
		assertThat(PiiMasker.mask(null)).isNull();
	}

}
