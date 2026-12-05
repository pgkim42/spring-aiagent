package dev.pgkim.expense.domain;

/** 판정 사유 하나: 코드와 사람이 읽을 한국어 설명. */
public record Reason(ReasonCode code, String message) {
}
