package dev.pgkim.expense.agent.review;

import org.jspecify.annotations.Nullable;

/**
 * 승인 전 병렬 검토 두 갈래의 결과 묶음.
 *
 * @param notes 정책 검토 의견. null이면 검토 에이전트를 쓸 수 없었다는 뜻이다.
 * @param question 결정적 승인 질문(필수)
 */
public record ReviewBundle(@Nullable PolicyNotes notes, String question) {
}
