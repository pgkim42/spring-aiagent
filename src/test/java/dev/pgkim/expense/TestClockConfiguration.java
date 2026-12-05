package dev.pgkim.expense;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** 테스트 기준 시각을 2026-12-05 10:00(Asia/Seoul, 토요일)으로 고정한다. */
@TestConfiguration(proxyBeanMethods = false)
public class TestClockConfiguration {

	public static final ZoneId ZONE = ZoneId.of("Asia/Seoul");

	public static final Instant NOW = Instant.parse("2026-12-05T01:00:00Z");

	@Bean
	@Primary
	Clock fixedClock() {
		return Clock.fixed(NOW, ZONE);
	}

}
