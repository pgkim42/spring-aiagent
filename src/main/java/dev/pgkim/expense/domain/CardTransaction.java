package dev.pgkim.expense.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 카드사가 보낸 법인카드 승인 한 건. 판정과 지급은 금액, 통화, 승인 시각, 가맹점을 영수증이 아니라 이 값에서 읽는다.
 * 카드사 입구({@code CardFeedService})가 금액은 양수이고 통화 단위에 맞으며 승인 시각이 미래가 아님을 확인한 뒤에만 만들어진다.
 *
 * @param id 내부 식별자. 신청이 이 값으로 승인 건을 가리킨다.
 * @param approvalNo 카드사 승인번호. 같은 승인을 다시 보내도 한 건만 남기는 키다.
 * @param employeeId 카드를 쓴 직원
 * @param amount 승인 금액
 * @param currency ISO 4217 통화 코드
 * @param approvedAt 승인 시각(Asia/Seoul 현지 시각)
 * @param merchant 카드사에 등록된 가맹점명
 */
public record CardTransaction(UUID id, String approvalNo, String employeeId, BigDecimal amount, String currency,
		LocalDateTime approvedAt, String merchant) {

	/** 같은 승인번호로 다시 받은 내용이 처음 받은 승인과 같은지. 금액은 소수 자릿수 표기 차이를 무시한다. */
	public boolean sameApprovalAs(CardTransaction other) {
		return this.approvalNo.equals(other.approvalNo) && this.employeeId.equals(other.employeeId)
				&& this.amount.compareTo(other.amount) == 0 && this.currency.equals(other.currency)
				&& this.approvedAt.equals(other.approvedAt) && this.merchant.equals(other.merchant);
	}

}
