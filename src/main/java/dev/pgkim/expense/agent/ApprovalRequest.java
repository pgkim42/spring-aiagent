package dev.pgkim.expense.agent;

import dev.pgkim.expense.agent.review.PolicyNotes;
import dev.pgkim.expense.domain.Assessment;

import org.jspecify.annotations.Nullable;

/** 관리자 승인 대기로 실행이 중단될 때 호출자에게 전달되는 페이로드. */
public record ApprovalRequest(String question, Assessment assessment, @Nullable PolicyNotes reviewNotes) {
}
