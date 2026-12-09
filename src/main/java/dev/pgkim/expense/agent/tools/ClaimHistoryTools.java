package dev.pgkim.expense.agent.tools;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.pgkim.expense.agent.AgentAttributes;
import dev.pgkim.expense.agent.Caller;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimRepository.RecentClaim;

import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** 호출자 본인의 최근 청구 이력을 읽기 전용으로 조회하는 도구. 조회 대상은 모델이 아니라 실행 컨텍스트가 정한다. */
@Component
public class ClaimHistoryTools {

	private static final int MAX_DAYS = 90;

	private final ClaimRepository claimRepository;

	private final Clock clock;

	public ClaimHistoryTools(ClaimRepository claimRepository, Clock clock) {
		this.claimRepository = claimRepository;
		this.clock = clock;
	}

	@Tool(description = "요청자 본인의 최근 경비 신청 내역을 조회한다. 중복 신청 여부를 판단할 때 쓴다.")
	public String findMyRecentClaims(@ToolParam(description = "오늘부터 거슬러 올라갈 일수(1~90)") int days,
			ToolContext toolContext) {
		ExecutionContext context = ExecutionContext.from(toolContext.getContext());
		Caller caller = context.requireAttribute(AgentAttributes.CALLER);
		// 실행 ID는 저장된 청구 ID다. 처리 중인 청구와 그 카드 승인 건은 목록에서 뺀다.
		UUID currentClaimId = UUID.fromString(context.getRoot().getRunId().runId());
		int window = Math.clamp(days, 1, MAX_DAYS);
		LocalDate since = LocalDate.now(this.clock).minusDays(window);
		List<RecentClaim> claims = this.claimRepository.findRecentForExtraction(caller.employeeId(), since,
				currentClaimId);
		if (claims.isEmpty()) {
			return "최근 신청 없음";
		}
		return claims.stream()
			.map((claim) -> "%s | %s | %s | %s | %s".formatted(claim.id().toString().substring(0, 8), claim.status(),
					(claim.amount() != null) ? claim.amount().toPlainString() : "-",
					(claim.merchant() != null) ? claim.merchant() : "-",
					(claim.spentAt() != null) ? claim.spentAt() : "-"))
			.collect(Collectors.joining("\n"));
	}

}
