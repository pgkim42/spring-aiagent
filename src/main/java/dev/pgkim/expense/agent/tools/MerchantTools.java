package dev.pgkim.expense.agent.tools;

import dev.pgkim.expense.domain.MerchantRepository;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

/** 가맹점 디렉터리를 읽기 전용으로 조회하는 도구. */
@Component
public class MerchantTools {

	private final MerchantRepository merchantRepository;

	public MerchantTools(MerchantRepository merchantRepository) {
		this.merchantRepository = merchantRepository;
	}

	@Tool(description = "가맹점 이름으로 사내 가맹점 디렉터리를 조회해 정식 이름과 비용 카테고리를 돌려준다.")
	public String lookupMerchant(@ToolParam(description = "영수증에 적힌 가맹점 이름") String name) {
		return this.merchantRepository.findByName(name)
			.map((merchant) -> merchant.displayName() + " (카테고리: " + merchant.category() + ")")
			.orElse("등록되지 않은 가맹점");
	}

}
