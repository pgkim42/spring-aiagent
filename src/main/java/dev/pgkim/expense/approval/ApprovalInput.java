package dev.pgkim.expense.approval;

import org.jspecify.annotations.Nullable;

/** 승인/반려 요청 본문. */
public record ApprovalInput(boolean approved, @Nullable String comment) {
}
