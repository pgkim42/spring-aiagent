package dev.pgkim.expense.agent.review;

import java.util.List;

/**
 * 정책 검토 에이전트가 관리자에게 남기는 참고 의견. 판정에는 쓰지 않는다.
 *
 * @param summary 적용될 수 있는 규정과 이유에 대한 짧은 설명
 * @param concerns 관리자가 살펴볼 만한 우려 사항
 */
public record PolicyNotes(String summary, List<String> concerns) {
}
