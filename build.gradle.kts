plugins {
	java
	id("org.springframework.boot") version "4.2.0"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "dev.pgkim"
version = "0.0.1-SNAPSHOT"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

repositories {
	mavenCentral()
}

extra["springAiVersion"] = "2.1.0"
val springAiAgentVersion = "0.8.0"

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.flywaydb:flyway-database-postgresql")
	implementation("org.springframework.ai:spring-ai-starter-model-openai")
	implementation("org.springframework.ai:spring-ai-starter-model-session-jdbc")
	implementation("org.springframework.experimental.ai:spring-ai-agent:$springAiAgentVersion")
	implementation("org.springframework.experimental.ai:spring-ai-agent-checkpoint:$springAiAgentVersion")
	implementation("org.springframework.experimental.ai:spring-ai-agent-session:$springAiAgentVersion")
	developmentOnly("org.springframework.boot:spring-boot-docker-compose")
	runtimeOnly("org.postgresql:postgresql")
	developmentOnly("org.springframework.ai:spring-ai-spring-boot-docker-compose")
	testImplementation("org.springframework.boot:spring-boot-starter-actuator-test")
	testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.springframework.ai:spring-ai-spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.springframework.experimental.ai:spring-ai-agent-test:$springAiAgentVersion")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

dependencyManagement {
	imports {
		mavenBom("org.springframework.ai:spring-ai-bom:${property("springAiVersion")}")
	}
}

tasks.withType<Test> {
	useJUnitPlatform()
	// Colima를 쓰는 macOS에서는 /var/run/docker.sock이 없어서 Testcontainers가 Docker를 찾지 못한다.
	// Colima 소켓이 있으면 DOCKER_HOST(없을 때만)와, Ryuk 컨테이너가 VM 안에서 마운트할 소켓 경로를 지정한다.
	val colimaSocket = file("${System.getProperty("user.home")}/.colima/default/docker.sock")
	val dockerHost = System.getenv("DOCKER_HOST")
	if (colimaSocket.exists() && (dockerHost == null || dockerHost.contains(".colima/"))) {
		if (dockerHost == null) {
			environment("DOCKER_HOST", "unix://${colimaSocket.absolutePath}")
		}
		if (System.getenv("TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE") == null) {
			environment("TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE", "/var/run/docker.sock")
		}
	}
}

// 기본 테스트: 실제 모델(태그 llm)을 부르지 않는다.
tasks.test {
	useJUnitPlatform {
		excludeTags("llm")
	}
}

// 실제 모델 테스트: CLIProxyAPI와 CLIPROXY_API_KEY, EXPENSE_AGENT_MODEL이 필요하다.
val llmTest by tasks.registering(Test::class) {
	description = "Runs tests tagged 'llm' against the real model through CLIProxyAPI."
	group = "verification"
	testClassesDirs = sourceSets.test.get().output.classesDirs
	classpath = sourceSets.test.get().runtimeClasspath
	useJUnitPlatform {
		includeTags("llm")
	}
	System.getProperties()
		.filterKeys { it.toString().startsWith("eval.") || it.toString().startsWith("spring.ai.") }
		.forEach { (key, value) -> systemProperty(key.toString(), value) }
	// 프로젝트 루트의 .env(git 제외)에 있는 값은 셸 환경 변수가 없을 때만 쓴다.
	val dotEnv = file(".env")
	if (dotEnv.exists()) {
		dotEnv.readLines()
			.map { it.trim() }
			.filter { it.isNotEmpty() && !it.startsWith("#") && it.contains("=") }
			.map { it.substringBefore("=").trim() to it.substringAfter("=").trim() }
			.filter { (key, _) -> System.getenv(key) == null }
			.forEach { (key, value) -> environment(key, value) }
	}
	outputs.upToDateWhen { false }
	shouldRunAfter(tasks.test)
}
