package dev.pgkim.expense.agent;

final class ClaimMessages {

	private ClaimMessages() {
	}

	static String userMessage(ClaimRequest r) {
		return "기준일: " + r.referenceDate() + "\n영수증:\n" + r.receiptText() + "\n메모: "
				+ (r.memo() == null ? "" : r.memo());
	}

}
