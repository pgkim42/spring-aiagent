package dev.pgkim.expense.policy;

import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.DuplicateCheck;
import dev.pgkim.expense.domain.ExtractedExpense;
import dev.pgkim.expense.domain.MerchantRepository;

import org.springframework.stereotype.Component;

/** 같은 사원·금액·가맹점이 ±1일 안에 이미 접수됐는지 확인한다. */
@Component
public class DuplicateDetector {

	private final ClaimRepository claims;

	public DuplicateDetector(ClaimRepository claims) {
		this.claims = claims;
	}

	public DuplicateCheck check(String employeeId, UUID claimId, ExtractedExpense e) {
		if (e.amount() == null || e.merchant() == null || e.spentAt() == null) {
			return DuplicateCheck.none();
		}
		List<UUID> candidates = this.claims.findDuplicateCandidates(employeeId, claimId, e.amount(),
				MerchantRepository.normalize(e.merchant()), e.spentAt().minusDays(1), e.spentAt().plusDays(1));
		return new DuplicateCheck(!candidates.isEmpty(), candidates);
	}

}
