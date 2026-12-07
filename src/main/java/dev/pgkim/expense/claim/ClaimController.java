package dev.pgkim.expense.claim;

import java.net.URI;
import java.security.Principal;
import java.util.List;
import java.util.UUID;

import dev.pgkim.expense.domain.ClaimRepository.RecentClaim;

import jakarta.validation.Valid;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/claims")
class ClaimController {

	private final ClaimService service;

	ClaimController(ClaimService service) {
		this.service = service;
	}

	@GetMapping
	List<RecentClaim> list(Principal principal) {
		return this.service.recent(principal.getName());
	}

	@PostMapping
	ResponseEntity<ClaimView> submit(Principal principal, @Valid @RequestBody ClaimInput input) {
		ClaimView view = this.service.submit(principal.getName(), input);
		return ResponseEntity.created(URI.create("/api/claims/" + view.id())).body(view);
	}

	@PostMapping(path = "/stream", consumes = MediaType.APPLICATION_JSON_VALUE,
			produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	SseEmitter stream(Principal principal, @Valid @RequestBody ClaimInput input) {
		return this.service.stream(principal.getName(), input);
	}

	@GetMapping("/{id}")
	ResponseEntity<ClaimView> get(Principal principal, @PathVariable UUID id) {
		return ResponseEntity.of(this.service.find(principal.getName(), id));
	}

	/** 관리자 결정 전에 실패했거나 멈춘 본인 신청을 다시 실행한다. 대상이 아니면 409, 남의 신청이면 404다. */
	@PostMapping("/{id}/retry")
	ClaimView retry(Principal principal, @PathVariable UUID id) {
		return this.service.retry(principal.getName(), id);
	}

}
