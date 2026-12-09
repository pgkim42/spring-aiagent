package dev.pgkim.expense.assistant;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import dev.pgkim.expense.agent.AgentAttributes;
import dev.pgkim.expense.agent.Caller;
import dev.pgkim.expense.domain.ClaimRepository;
import dev.pgkim.expense.domain.ClaimRepository.ClaimRow;
import dev.pgkim.expense.domain.ClaimRepository.RecentClaim;
import org.jspecify.annotations.Nullable;

import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** 도우미가 호출자 본인의 신청을 조회·취소하는 도구. 신원은 인자가 아니라 실행 컨텍스트에서만 읽는다. */
@Component
public class MyClaimsTools {

	private static final int DAYS = 90;

	private static final String NOT_FOUND = "해당 신청을 찾을 수 없음";

	private final ClaimRepository claims;

	private final CheckpointStore checkpointStore;

	private final Clock clock;

	public MyClaimsTools(ClaimRepository claims, CheckpointStore checkpointStore, Clock clock) {
		this.claims = claims;
		this.checkpointStore = checkpointStore;
		this.clock = clock;
	}

	@Tool(description = "내 경비 신청 내역을 최근 90일 범위에서 조회한다. 상태를 주면 그 상태만 보여준다.")
	public String listMyClaims(
			@ToolParam(required = false, description = "상태 필터(예: PENDING_APPROVAL, APPROVED, REJECTED, CANCELLED). 생략하면 전체") @Nullable String status,
			ToolContext toolContext) {
		Caller caller = caller(toolContext);
		List<RecentClaim> found = this.claims.findRecent(caller.employeeId(), LocalDate.now(this.clock).minusDays(DAYS))
			.stream()
			.filter((claim) -> status == null || status.isBlank() || claim.status().name().equalsIgnoreCase(status.strip()))
			.toList();
		if (found.isEmpty()) {
			return "신청 내역 없음";
		}
		return found.stream()
			.map((claim) -> "%s | %s | %s | %s | %s".formatted(claim.id(), claim.status(),
					(claim.amount() != null) ? claim.amount().toPlainString() : "-",
					(claim.merchant() != null) ? claim.merchant() : "-",
					(claim.spentAt() != null) ? claim.spentAt() : "-"))
			.collect(Collectors.joining("\n"));
	}

	@Tool(description = "내 경비 신청 한 건의 상세를 조회한다.")
	public String getMyClaim(@ToolParam(description = "신청 id(UUID 전체)") String claimId, ToolContext toolContext) {
		Caller caller = caller(toolContext);
		Optional<ClaimRow> row = parse(claimId).flatMap(this.claims::findById)
			.filter((claim) -> claim.employeeId().equals(caller.employeeId()));
		if (row.isEmpty()) {
			return NOT_FOUND;
		}
		ClaimRow claim = row.get();
		StringBuilder text = new StringBuilder("id: ").append(claim.id()).append("\n상태: ").append(claim.status());
		if (claim.card() != null) {
			text.append("\n카드 승인 금액: ").append(claim.card().amount().stripTrailingZeros().toPlainString())
				.append(' ').append(claim.card().currency())
				.append("\n카드 가맹점: ").append(claim.card().merchant())
				.append("\n승인 시각: ").append(claim.card().approvedAt());
		}
		if (claim.extracted() != null) {
			text.append("\n영수증 금액: ").append(claim.extracted().amount())
				.append("\n영수증 가맹점: ").append(claim.extracted().merchant())
				.append("\n영수증 사용 시각: ").append(claim.extracted().spentAt());
		}
		if (claim.verdict() != null) {
			text.append("\n판정: ").append(claim.verdict());
		}
		claim.reasons().forEach((reason) -> text.append("\n- ").append(reason.message()));
		if (claim.approvalQuestion() != null) {
			text.append("\n승인 질문: ").append(claim.approvalQuestion());
		}
		return text.toString();
	}

	@Tool(description = "내 승인 대기 신청을 취소한다. 사용자가 취소 대상을 확인하고 동의한 뒤에만 호출한다.")
	public String cancelMyPendingClaim(@ToolParam(description = "신청 id(UUID 전체)") String claimId,
			ToolContext toolContext) {
		Caller caller = caller(toolContext);
		Optional<UUID> id = parse(claimId);
		if (id.isEmpty() || this.claims.cancelPending(id.get(), caller.employeeId()) != 1) {
			return "해당 신청을 찾을 수 없거나 취소할 수 없음";
		}
		// 멈춰 있던 승인 대기 실행의 체크포인트를 함께 치운다.
		this.checkpointStore.delete(new RunIdentification("claim-" + id.get(), id.get().toString()));
		return "취소됨: " + id.get();
	}

	private static Caller caller(ToolContext toolContext) {
		return ExecutionContext.from(toolContext.getContext()).requireAttribute(AgentAttributes.CALLER);
	}

	private static Optional<UUID> parse(String claimId) {
		try {
			return Optional.of(UUID.fromString(claimId.strip()));
		}
		catch (IllegalArgumentException ex) {
			return Optional.empty();
		}
	}

}
