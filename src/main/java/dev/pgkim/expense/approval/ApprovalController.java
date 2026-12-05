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

	@PostMapping("/{id}")
	ClaimView decide(Principal principal, @PathVariable UUID id, @Valid @RequestBody ApprovalInput input) {
		return this.service.decide(principal.getName(), id, input);
	}

}
