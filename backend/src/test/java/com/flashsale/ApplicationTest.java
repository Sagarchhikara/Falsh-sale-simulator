package com.flashsale;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Starts the whole application against a real, temporary PostgreSQL. */
@Testcontainers
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class ApplicationTest {

	@Container
	@ServiceConnection
	static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16-alpine");

	@LocalServerPort
	int port;

	@Autowired
	JdbcClient jdbc;

	@Test
	void healthIsUpIncludingTheDatabase() throws Exception {
		HttpResponse<String> response = getHealth("http://localhost:5173");

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.body()).contains("\"db\":{\"status\":\"UP\"}");
	}

	@Test
	void onlyTheFrontendOriginMayReadHealth() throws Exception {
		assertThat(getHealth("http://localhost:5173").headers().firstValue("Access-Control-Allow-Origin"))
				.contains("http://localhost:5173");
		assertThat(getHealth("http://evil.example").headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
	}

	@Test
	void flywayRanTheFirstMigration() {
		boolean success = jdbc.sql("SELECT success FROM flyway_schema_history WHERE version = '1'")
				.query(Boolean.class)
				.single();

		assertThat(success).isTrue();
	}

	private HttpResponse<String> getHealth(String origin) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
				.header("Origin", origin)
				.build();
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(request, BodyHandlers.ofString());
		}
	}
}
