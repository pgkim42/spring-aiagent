package dev.pgkim.expense.approval;

import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/** 승인/반려 요청 본문. */
public record ApprovalInput(boolean approved, @Nullable @Size(max = 500) String comment) {
}
