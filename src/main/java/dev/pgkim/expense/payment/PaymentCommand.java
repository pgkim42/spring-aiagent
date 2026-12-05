package dev.pgkim.expense.payment;

import java.math.BigDecimal;
import java.util.UUID;

/** 결제 요청. {@code idempotencyKey}가 같으면 같은 결제로 취급한다. */
public record PaymentCommand(String idempotencyKey, UUID claimId, String employeeId, BigDecimal amount,
		String currency) {
}
