package dev.pgkim.expense.agent;

import java.time.LocalDate;
import java.util.UUID;

import dev.pgkim.expense.domain.CardTransaction;

import org.jspecify.annotations.Nullable;

/**
 * 청구 실행 한 건의 입력. 추출 모델에는 영수증과 메모, 기준일만 넘기고 카드 승인 값은 넘기지 않는다({@link ClaimMessages}).
 * 모델이 카드 값을 보고 베끼면 영수증과 카드의 대사가 의미 없어지기 때문이다.
 */
public record ClaimRequest(UUID claimId, CardTransaction card, String receiptText, @Nullable String memo,
		LocalDate referenceDate) {

}
