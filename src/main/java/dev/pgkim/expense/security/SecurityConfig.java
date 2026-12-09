package dev.pgkim.expense.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;

/**
 * 보안 설정. 학습용 인메모리 사용자 + HTTP Basic.
 * 실무에서는 사내 IdP(OIDC 등)로 교체한다.
 */
@Configuration(proxyBeanMethods = false)
public class SecurityConfig {

	private static final String PASSWORD = "{noop}pass"; // 학습 전용

	@Bean
	InMemoryUserDetailsManager userDetailsService() {
		return new InMemoryUserDetailsManager(
				user("alice", "EMPLOYEE"),
				user("carol", "EMPLOYEE"),
				user("bob", "MANAGER", "EMPLOYEE"),
				user("dave", "MANAGER", "EMPLOYEE"),
				// 카드사 시스템 계정. 승인 내역을 보내기만 하고 직원 API는 쓰지 못한다.
				user("cardco", "CARD_ISSUER"));
	}

	private static UserDetails user(String username, String... roles) {
		return User.withUsername(username).password(PASSWORD).roles(roles).build();
	}

	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http) {
		http
				.httpBasic(Customizer.withDefaults())
				.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
				// 세션/쿠키를 쓰지 않는 stateless JSON API는 브라우저가 자격 증명을 자동 첨부하지 않으므로
				// CSRF 공격 면이 없다. 그래서 CSRF 보호를 끈다.
				.csrf(AbstractHttpConfigurer::disable)
				.authorizeHttpRequests(auth -> auth
						// 오류 디스패치(/error)를 막으면 404/409 같은 실제 상태가 403으로 덮인다.
						.requestMatchers("/error").permitAll()
						.requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
						// 화면 파일(정적 HTML/JS/CSS)은 공개한다. 데이터는 화면이 /api를 Basic 인증으로 부를 때만 나간다.
						.requestMatchers("/", "/index.html", "/ui/**").permitAll()
						// 판정과 지급이 믿는 카드 승인 값은 카드사 계정만 넣을 수 있다. 직원이 넣을 수 있으면 영수증을 믿는 것과 같다.
						.requestMatchers("/api/card-feed/**").hasRole("CARD_ISSUER")
						.requestMatchers("/api/approvals/**").hasRole("MANAGER")
						.requestMatchers("/actuator/**").hasRole("MANAGER")
						.requestMatchers("/api/**").hasRole("EMPLOYEE")
						.anyRequest().denyAll());
		return http.build();
	}

}
