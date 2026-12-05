package dev.pgkim.expense.claim;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/** 경비 청구 요청 본문. */
public record ClaimInput(@NotBlank @Size(max = 4000) String receiptText, @Nullable @Size(max = 500) String memo) {
}
