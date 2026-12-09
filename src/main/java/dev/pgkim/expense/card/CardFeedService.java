package dev.pgkim.expense.card;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.UUID;

import dev.pgkim.expense.domain.CardTransaction;
import dev.pgkim.expense.domain.CardTransactionRepository;
import dev.pgkim.expense.domain.EmployeeRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 카드사 승인 내역의 입구. 판정과 지급이 믿고 쓰는 값이라 여기서 의미까지 확인한 뒤에만 {@link CardTransaction}을 만든다.
 * 카드사는 응답을 받지 못하면 같은 승인을 다시 보내므로, 승인번호가 같고 내용도 같으면 처음 저장한 건을 그대로 돌려준다.
 */
@Service
public class CardFeedService {

	/** 저장 결과. {@code created}가 false면 같은 승인을 이미 받은 것이다. */
	public record Received(CardTransaction transaction, boolean created) {
	}

	private final CardTransactionRepository cards;

	private final EmployeeRepository employees;

	private final Clock clock;

	public CardFeedService(CardTransactionRepository cards, EmployeeRepository employees, Clock clock) {
		this.cards = cards;
		this.employees = employees;
		this.clock = clock;
	}

	public Received receive(CardApprovalInput input) {
		CardTransaction received = parse(input);
		if (this.cards.insertIfAbsent(received)) {
			return new Received(received, true);
		}
		CardTransaction existing = this.cards.findByApprovalNo(input.approvalNo()).orElseThrow();
		if (!existing.sameApprovalAs(received)) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 승인번호로 다른 승인 내용이 이미 접수됐습니다");
		}
		return new Received(existing, false);
	}

	private CardTransaction parse(CardApprovalInput input) {
		Currency currency;
		try {
			currency = Currency.getInstance(input.currency());
		}
		catch (IllegalArgumentException ex) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "알 수 없는 통화 코드입니다: " + input.currency());
		}
		// 원화 17.8처럼 통화의 최소 단위보다 잘게 쪼갠 금액은 실제 승인일 수 없다. 단위가 없는 통화(-1)는 검사하지 않는다.
		int digits = currency.getDefaultFractionDigits();
		if (digits >= 0 && input.amount().stripTrailingZeros().scale() > digits) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
					"%s 금액은 소수 %d자리까지입니다: %s".formatted(input.currency(), digits, input.amount().toPlainString()));
		}
		LocalDateTime approvedAt = input.approvedAt();
		if (approvedAt.isAfter(LocalDateTime.now(this.clock))) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "승인 시각이 미래입니다: " + approvedAt);
		}
		if (this.employees.findById(input.employeeId()).isEmpty()) {
			throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "등록되지 않은 사원입니다: " + input.employeeId());
		}
		// PostgreSQL timestamp와 같은 정밀도로 맞춰야 저장 전후에 같은 승인 시각으로 비교된다.
		LocalDateTime storedApprovalTime = approvedAt.plusNanos(500).truncatedTo(ChronoUnit.MICROS);
		return new CardTransaction(UUID.randomUUID(), input.approvalNo(), input.employeeId(), input.amount(),
				input.currency(), storedApprovalTime, input.merchant());
	}

}
