package dev.pgkim.expense.domain;

import java.util.List;

/**
 * 결정적 판정과 그 사유. 판정은 카드 승인 값(금액, 통화, 시각, 가맹점)과 영수증에서 읽은 값(카테고리, 참석자)으로 내리고,
 * 영수증의 금액, 통화, 날짜는 카드 승인과 맞는지 대조하는 데만 쓴다.
 *
 * @param card 신청한 카드 승인 건
 * @param extracted 모델이 영수증에서 읽은 값
 * @param verdict 판정
 * @param reasons 판정 사유
 */
public record Assessment(CardTransaction card, ExtractedExpense extracted, Verdict verdict, List<Reason> reasons) {
}
