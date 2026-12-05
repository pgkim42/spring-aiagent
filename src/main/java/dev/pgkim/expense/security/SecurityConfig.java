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
				user("dave", "MANAGER", "EMPLOYEE"));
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
						.requestMatchers("/api/approvals/**").hasRole("MANAGER")
						.requestMatchers("/actuator/**").hasRole("MANAGER")
						.requestMatchers("/api/**").authenticated()
						.anyRequest().denyAll());
		return http.build();
	}

}
