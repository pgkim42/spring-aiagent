package dev.pgkim.expense.card;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 카드사가 보내는 승인 한 건의 요청 본문. 여기서는 모양만 검사하고, 통화 단위와 승인 시각, 사원 확인은
 * {@link CardFeedService}가 한다.
 */
public record CardApprovalInput(@NotBlank @Size(max = 50) String approvalNo,
		@NotBlank @Size(max = 50) String employeeId,
		@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal amount,
		@NotNull @Pattern(regexp = "[A-Z]{3}") String currency, @NotNull LocalDateTime approvedAt,
		@NotBlank @Size(max = 100) String merchant) {
}
