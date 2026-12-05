package dev.pgkim.expense.assistant;

import java.net.URI;

import org.springframework.ai.agent.RunException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice(assignableTypes = AssistantController.class)
class AssistantExceptionHandler {

	/** SessionFeature가 던지는 "Session '%s' was changed by another run while run %s was executing". */
	private static final String CONCURRENT_MARKER = "was changed by another run";

	/** 예외 메시지에 대화 내용이 섞일 수 있어 응답에 싣지 않는다. */
	@ExceptionHandler(RunException.class)
	ProblemDetail runFailure(RunException ex) {
		return sessionBusy(ex) ? busy() : modelFailure();
	}

	@ExceptionHandler(IllegalStateException.class)
	ProblemDetail illegalState(IllegalStateException ex) {
		if (sessionBusy(ex)) {
			return busy();
		}
		throw ex;
	}

	private static boolean sessionBusy(Throwable ex) {
		for (Throwable t = ex; t != null; t = (t.getCause() == t) ? null : t.getCause()) {
			if (t instanceof IllegalStateException && t.getMessage() != null
					&& t.getMessage().contains(CONCURRENT_MARKER)) {
				return true;
			}
		}
		return false;
	}

	private static ProblemDetail busy() {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
				"같은 대화에서 다른 요청이 처리 중입니다. 잠시 후 다시 시도하세요");
		problem.setType(URI.create("/problems/session-busy"));
		problem.setTitle("Session busy");
		return problem;
	}

	private static ProblemDetail modelFailure() {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "모델 호출에 실패했습니다");
		problem.setType(URI.create("/problems/model-failure"));
		problem.setTitle("Model failure");
		return problem;
	}

}
