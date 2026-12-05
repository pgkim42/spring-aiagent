package dev.pgkim.expense.domain;

import java.util.List;
import java.util.UUID;

/** 중복 신청 검사 결과. */
public record DuplicateCheck(boolean suspected, List<UUID> matches) {

	public static DuplicateCheck none() {
		return new DuplicateCheck(false, List.of());
	}

}
