package dev.pgkim.expense.domain;

import java.util.List;

/** 추출 결과와 결정적 판정, 그 사유. */
public record Assessment(ExtractedExpense extracted, Verdict verdict, List<Reason> reasons) {
}
