package dev.pgkim.expense.agent;

import java.time.LocalDate;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

public record ClaimRequest(UUID claimId, String receiptText, @Nullable String memo, LocalDate referenceDate) {

}
