package dev.pgkim.expense.agent;

import org.jspecify.annotations.Nullable;

/** 관리자의 승인/반려 결정. 중단된 실행을 재개할 때 노드로 전달되는 값이다. */
public record ManagerDecision(boolean approved, @Nullable String comment, String managerId) {
}
