package dev.pgkim.expense.approval;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.claim.ClaimView;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/approvals")
class ApprovalController {

	private final ApprovalService service;

	ApprovalController(ApprovalService service) {
		this.service = service;
	}

	@GetMapping
	List<ApprovalView> pending(Principal principal) {
		return this.service.pending(principal.getName());
	}

	@GetMapping("/stuck")
	List<StuckDecisionView> stuck(Principal principal) {
		return this.service.stuck(principal.getName());
	}

	@PostMapping("/{id}")
	ClaimView decide(Principal principal, @PathVariable UUID id, @Valid @RequestBody ApprovalInput input) {
		return this.service.decide(principal.getName(), id, input);
	}

	/** 내가 내린 결정이 실행에 전달되는 도중 멈춘 건을 같은 결정으로 다시 이어 간다. 대상이 아니면 409다. */
	@PostMapping("/{id}/retry")
	ClaimView retry(Principal principal, @PathVariable UUID id) {
		return this.service.retry(principal.getName(), id);
	}

}
