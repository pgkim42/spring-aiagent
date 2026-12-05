package dev.pgkim.expense.agent;

/**
 * 에이전트 실행의 신청자. 인증과 신청 기록에서 만들어지며 모델이 위조할 수 없다.
 *
 * @param employeeId 신청자 직원 ID(로그인 사용자명과 같다)
 */
public record Caller(String employeeId) {
}
