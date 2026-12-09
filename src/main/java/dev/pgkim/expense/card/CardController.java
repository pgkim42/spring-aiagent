package dev.pgkim.expense.card;

import java.net.URI;
import java.security.Principal;
import java.util.List;

import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.CardTransactionRepository;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 카드사가 승인 내역을 보내는 입구(CARD_ISSUER)와 직원이 신청할 승인 건을 고르는 목록(EMPLOYEE). */
@RestController
class CardController {

	private final CardFeedService feed;

	private final CardTransactionRepository cards;

	CardController(CardFeedService feed, CardTransactionRepository cards) {
		this.feed = feed;
		this.cards = cards;
	}

	/** 새 승인이면 201, 같은 승인을 다시 보낸 것이면 처음 저장한 건과 200이다. */
	@PostMapping("/api/card-feed/approvals")
	ResponseEntity<CardTransaction> receive(@Valid @RequestBody CardApprovalInput input) {
		CardFeedService.Received received = this.feed.receive(input);
		if (received.created()) {
			return ResponseEntity.created(URI.create("/api/card-transactions/" + received.transaction().id()))
				.body(received.transaction());
		}
		return ResponseEntity.ok(received.transaction());
	}

	/** 아직 신청하지 않은 내 카드 승인 건. */
	@GetMapping("/api/card-transactions")
	List<CardTransaction> claimable(Principal principal) {
		return this.cards.findClaimable(principal.getName());
	}

}
