package com.flashsale;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.TestSocketUtils;
import org.springframework.test.web.servlet.client.RestTestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.flashsale.common.Tokens;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Starts the whole application once, against a real, temporary PostgreSQL and Redis. All test classes share them,
 * so every test must create its own data and never assume that a table is empty.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = {
		"JWT_SECRET=only-for-tests-0123456789-0123456789",
		"PAYMENT_SECRET=" + IntegrationTest.PAYMENT_SECRET,
		"ADMIN_EMAIL= Admin@Example.com ",
		"ADMIN_PASSWORD=" + IntegrationTest.ADMIN_PASSWORD })
@Import(IntegrationTest.Database.class)
@ActiveProfiles("loadtest")
public abstract class IntegrationTest {

	protected static final String PAYMENT_SECRET = "only-for-tests-payment-0123456789-0123";
	protected static final String ADMIN_EMAIL = "admin@example.com";
	protected static final String ADMIN_PASSWORD = "admin-password";

	@TestConfiguration(proxyBeanMethods = false)
	static class Database {
		@Bean
		@ServiceConnection
		PostgreSQLContainer postgres() {
			return new PostgreSQLContainer("postgres:16-alpine");
		}

		/** Its port is fixed, so that a test can stop Redis and start it again at the same address. */
		@Bean
		@ServiceConnection(name = "redis")
		GenericContainer<?> redis() {
			var redis = new GenericContainer<>("redis:8-alpine").withExposedPorts(6379);
			redis.setPortBindings(List.of("127.0.0.1:" + TestSocketUtils.findAvailableTcpPort() + ":6379"));
			return redis;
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

	@Autowired
	private Tokens tokens;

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
		return call(method, path, token, body, Map.of());
	}

	protected Reply call(HttpMethod method, String path, String token, Object body, Map<String, String> headers) {
		var request = http.method(method).uri(path);
		headers.forEach(request::header);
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

	/** A buyer made directly in the database, because BCrypt would slow down tests with 1,000 of them. */
	protected String newBuyerToken() {
		UUID id = jdbc.sql("INSERT INTO users (email, password_hash, role) VALUES (:email, '!', 'BUYER') RETURNING id")
				.param("email", UUID.randomUUID() + "@example.com").query(UUID.class).single();
		return tokens.create(id, "BUYER");
	}

	/** An open sale. It uses SQL because the admin API rightly refuses NAIVE. */
	protected UUID openSale(String strategy, int stock) {
		return jdbc.sql("""
				WITH product AS (
				  INSERT INTO products (name, description, image_url, price_paise)
				  VALUES ('Keyboard', 'x', '/x.webp', 249900) RETURNING id
				)
				INSERT INTO sales (product_id, total_stock, available_stock, starts_at, ends_at, hold_seconds, status,
				                   strategy, purpose)
				SELECT id, :stock, :stock, now() - interval '1 minute', now() + interval '1 hour', 300, 'PUBLISHED',
				       :strategy, 'LOADTEST' FROM product
				RETURNING id
				""").param("stock", stock).param("strategy", strategy).query(UUID.class).single();
	}

	protected Reply reserve(UUID saleId, String token, UUID key) {
		return call(HttpMethod.POST, "/api/sales/" + saleId + "/reserve", token, null,
				Map.of("Idempotency-Key", key.toString()));
	}

	/** Holds one unit and returns the order ID. */
	protected UUID hold(UUID saleId, String token) {
		Reply reply = reserve(saleId, token, UUID.randomUUID());
		assertThat(reply.status()).as(reply.body().toString()).isEqualTo(201);
		return UUID.fromString(reply.text("orderId"));
	}

	protected int availableStock(UUID saleId) {
		return jdbc.sql("SELECT available_stock FROM sales WHERE id = :id").param("id", saleId).query(Integer.class)
				.single();
	}

	/** The stock rule from the spec: 0 is correct. */
	protected int stockDifference(UUID saleId) {
		return jdbc.sql("""
				SELECT s.total_stock - s.available_stock - count(o.id)
				FROM sales s LEFT JOIN orders o ON o.sale_id = s.id AND o.status IN ('RESERVED', 'PAID')
				WHERE s.id = :id GROUP BY s.id
				""").param("id", saleId).query(Integer.class).single();
	}

	/** Runs the action many times at once: everyone waits at a gate that opens for all together. */
	protected static List<Reply> together(int times, IntFunction<Reply> action) throws Exception {
		var gate = new CountDownLatch(1);
		try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
			List<Future<Reply>> results = new ArrayList<>();
			for (int i = 0; i < times; i++) {
				int number = i;
				results.add(threads.submit(() -> {
					gate.await();
					return action.apply(number);
				}));
			}
			gate.countDown();
			List<Reply> replies = new ArrayList<>();
			for (Future<Reply> result : results) {
				replies.add(result.get());
			}
			return replies;
		}
	}
}
