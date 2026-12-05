package dev.pgkim.expense.claim;

import java.net.URI;
import java.security.Principal;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/claims")
class ClaimController {

	private final ClaimService service;

	ClaimController(ClaimService service) {
		this.service = service;
	}

	@PostMapping
	ResponseEntity<ClaimView> submit(Principal principal, @Valid @RequestBody ClaimInput input) {
		ClaimView view = this.service.submit(principal.getName(), input);
		return ResponseEntity.created(URI.create("/api/claims/" + view.id())).body(view);
	}

	@GetMapping("/{id}")
	ResponseEntity<ClaimView> get(Principal principal, @PathVariable UUID id) {
		return ResponseEntity.of(this.service.find(principal.getName(), id));
	}

}
