package dev.pgkim.expense.agent.review;

import dev.pgkim.expense.domain.DuplicateCheck;

import org.jspecify.annotations.Nullable;

/**
 * 병렬 검토 두 갈래의 결과 묶음.
 *
 * @param notes 정책 검토 의견. null이면 검토 에이전트를 쓸 수 없었다는 뜻이다.
 * @param duplicate 결정적 중복 검사 결과(필수)
 */
public record ReviewBundle(@Nullable PolicyNotes notes, DuplicateCheck duplicate) {
}
