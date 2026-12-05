package dev.pgkim.expense.agent.tools;

import dev.pgkim.expense.domain.ExpenseCategory;
import dev.pgkim.expense.domain.ExpensePolicy;
import dev.pgkim.expense.domain.PolicyRepository;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** 정책 검토 에이전트 전용 읽기 도구. 카테고리별 경비 규정만 조회한다. */
@Component
public class PolicyTools {

	private final PolicyRepository policyRepository;

	public PolicyTools(PolicyRepository policyRepository) {
		this.policyRepository = policyRepository;
	}

	@Tool(description = "경비 카테고리(MEAL, TAXI, LODGING, BOOKS, SUPPLIES, ENTERTAINMENT, OTHER)의 한도·참석자·주말·심야·제출 기한 규정을 조회한다.")
	public String lookupPolicy(@ToolParam(description = "경비 카테고리 이름") String category) {
		ExpenseCategory parsed;
		try {
			parsed = ExpenseCategory.valueOf((category == null) ? "" : category.trim().toUpperCase());
		}
		catch (IllegalArgumentException ex) {
			return "알 수 없는 카테고리";
		}
		return this.policyRepository.findByCategory(parsed).map(PolicyTools::describe).orElse("알 수 없는 카테고리");
	}

	private static String describe(ExpensePolicy p) {
		return "카테고리 %s: 건당 한도 %s원, 참석자 %s, 주말 사용 %s, 심야 사용 %s, 제출 기한 사용일로부터 %d일".formatted(p.category(),
				p.perItemLimitKrw().toPlainString(), p.requiresAttendees() ? "필수" : "불필요",
				p.allowedOnWeekend() ? "허용" : "불가", p.allowedLateNight() ? "허용" : "불가", p.submitWithinDays());
	}

}
