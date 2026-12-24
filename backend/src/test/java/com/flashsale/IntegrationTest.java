package com.flashsale;

import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts the whole application once, against a real, temporary PostgreSQL. All test classes share both,
 * so every test must create its own data and never assume that a table is empty.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
		"JWT_SECRET=only-for-tests-0123456789-0123456789",
		"ADMIN_EMAIL= Admin@Example.com ",
		"ADMIN_PASSWORD=" + IntegrationTest.ADMIN_PASSWORD })
@Import(IntegrationTest.Database.class)
public abstract class IntegrationTest {

	protected static final String ADMIN_EMAIL = "admin@example.com";
	protected static final String ADMIN_PASSWORD = "admin-password";

	@TestConfiguration(proxyBeanMethods = false)
	static class Database {
		@Bean
		@ServiceConnection
		PostgreSQLContainer postgres() {
			return new PostgreSQLContainer("postgres:16-alpine");
		}
	}

	/** An HTTP answer: the status code and the parsed JSON body. */
	protected record Reply(int status, JsonNode body) {
		public String text(String field) {
			return body.path(field).asString();
		}
	}

	@LocalServerPort
	protected int port;

	@Autowired
	protected JdbcClient jdbc;

	private RestTestClient http;

	@BeforeEach
	void connect() {
		http = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
	}

	protected Reply get(String path, String token) {
		return call(HttpMethod.GET, path, token, null);
	}

	protected Reply post(String path, String token, Object body) {
		return call(HttpMethod.POST, path, token, body);
	}

	protected Reply call(HttpMethod method, String path, String token, Object body) {
		var request = http.method(method).uri(path);
		if (token != null) {
			request.header("Authorization", "Bearer " + token);
		}
		if (body != null) {
			request.contentType(MediaType.APPLICATION_JSON).body(body);
		}
		var result = request.exchange().expectBody(String.class).returnResult();
		String json = result.getResponseBody();
		return new Reply(result.getStatus().value(), JsonMapper.shared().readTree(json == null ? "{}" : json));
	}

	protected String login(String email, String password) {
		return post("/api/auth/login", null, Map.of("email", email, "password", password)).text("token");
	}

	protected String adminToken() {
		return login(ADMIN_EMAIL, ADMIN_PASSWORD);
	}
}
