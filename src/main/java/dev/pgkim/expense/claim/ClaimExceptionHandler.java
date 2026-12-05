package dev.pgkim.expense.claim;

import java.net.URI;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.ai.agent.RunException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ClaimExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ClaimExceptionHandler.class);

	/**
	 * 예외 메시지에 입력 내용이 섞일 수 있어 응답에는 싣지 않는다. 원인 추적을 위해 서버 로그에는 남긴다.
	 * 영수증과 메모는 입구에서 이미 마스킹돼 있다.
	 */
	@ExceptionHandler(RunException.class)
	ProblemDetail modelFailure(RunException ex) {
		log.warn("에이전트 실행 실패: runId={}", ex.getRunId(), ex);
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
