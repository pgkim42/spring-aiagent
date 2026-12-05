package dev.pgkim.expense.security;

import org.junit.jupiter.api.Test;

import dev.pgkim.expense.TestModelConfiguration;
import dev.pgkim.expense.TestcontainersConfiguration;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

@Import({ TestcontainersConfiguration.class, TestModelConfiguration.class })
@ActiveProfiles("test")
@SpringBootTest
@AutoConfigureMockMvc
class SecurityConfigTest {

	@Autowired
	MockMvc mvc;

	@Test
	void unauthenticatedApiCallIsUnauthorized() throws Exception {
		mvc.perform(get("/api/claims")).andExpect(
				org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
	}

	@Test
	void employeeCannotReachApprovals() throws Exception {
		mvc.perform(get("/api/approvals").with(httpBasic("carol", "pass"))).andExpect(
				org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden());
	}

	@Test
	void healthIsPublic() throws Exception {
		mvc.perform(get("/actuator/health")).andExpect(
				org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
	}

	@Test
	void managerPassesSecurityOnApprovals() throws Exception {
		int status = mvc.perform(get("/api/approvals").with(httpBasic("bob", "pass")))
				.andReturn().getResponse().getStatus();
		// 컨트롤러가 아직 없으므로 404여도 보안은 통과한 것이다.
		assertThat(status).isNotIn(401, 403);
	}

	@Test
	void uiFilesArePublic() throws Exception {
		mvc.perform(get("/index.html")).andExpect(
				org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
		mvc.perform(get("/ui/app.js")).andExpect(
				org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
		mvc.perform(get("/ui/app.css")).andExpect(
				org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
	}

	@Test
	void otherStaticPathsStayDenied() throws Exception {
		mvc.perform(get("/secret.txt")).andExpect(
				org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
	}

	@Test
	void xhrLoginFailureHasNoBrowserChallenge() throws Exception {
		// 화면은 이 헤더를 보내 브라우저 기본 로그인 팝업 없이 401을 직접 처리한다.
		var response = mvc.perform(get("/api/claims").with(httpBasic("alice", "wrong"))
				.header("X-Requested-With", "XMLHttpRequest")).andReturn().getResponse();
		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getHeader("WWW-Authenticate")).isNull();
	}

}
