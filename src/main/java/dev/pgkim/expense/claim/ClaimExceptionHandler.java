package dev.pgkim.expense.claim;

import java.net.URI;

import org.springframework.ai.agent.RunException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ClaimExceptionHandler {

	/** 예외 메시지에 영수증 원문이 섞일 수 있어 응답에 싣지 않는다. */
	@ExceptionHandler(RunException.class)
	ProblemDetail modelFailure(RunException ex) {
		if (hitIterationLimit(ex)) {
			ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY,
					"에이전트가 반복 한도 안에 끝내지 못했습니다");
			problem.setType(URI.create("/problems/agent-iteration-limit"));
			problem.setTitle("Agent iteration limit");
			return problem;
		}
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "모델 호출에 실패했습니다");
		problem.setType(URI.create("/problems/model-failure"));
		problem.setTitle("Model failure");
		return problem;
	}

	private static boolean hitIterationLimit(Throwable ex) {
		for (Throwable t = ex; t != null; t = (t.getCause() == t) ? null : t.getCause()) {
			if (t instanceof IllegalStateException && t.getMessage() != null
					&& t.getMessage().startsWith("Graph exceeded max iteration")) {
				return true;
			}
		}
		return false;
	}

}
