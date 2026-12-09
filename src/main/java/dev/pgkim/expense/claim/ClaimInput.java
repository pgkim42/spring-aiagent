package dev.pgkim.expense.claim;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

/** 경비 청구 요청 본문. 정산할 내 카드 승인 건 하나와 그 영수증, 메모다. */
public record ClaimInput(@NotNull UUID cardTransactionId, @NotBlank @Size(max = 4000) String receiptText,
		@Nullable @Size(max = 500) String memo) {
}
