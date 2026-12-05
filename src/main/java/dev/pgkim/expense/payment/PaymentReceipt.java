package dev.pgkim.expense.payment;

/** 결제 요청 접수 결과. {@code duplicate}가 true면 이미 접수된 요청이라 새로 만들지 않았다. */
public record PaymentReceipt(String paymentId, boolean duplicate) {
}
