package com.flashsale;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;

import org.junit.jupiter.api.Test;

class ApplicationTest extends IntegrationTest {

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
	void browserMayAskToSendATokenToTheApi() throws Exception {
		HttpRequest preflight = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/admin/sales"))
				.method("OPTIONS", HttpRequest.BodyPublishers.noBody())
				.header("Origin", "http://localhost:5173")
				.header("Access-Control-Request-Method", "POST")
				.header("Access-Control-Request-Headers", "authorization,content-type")
				.build();

		HttpResponse<String> response = send(preflight);

		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(response.headers().firstValue("Access-Control-Allow-Origin")).contains("http://localhost:5173");
	}

	@Test
	void flywayRanTheFirstMigration() {
		boolean success = jdbc.sql("SELECT success FROM flyway_schema_history WHERE version = '1'")
				.query(Boolean.class)
				.single();

		assertThat(success).isTrue();
	}

	private HttpResponse<String> getHealth(String origin) throws Exception {
		return send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/actuator/health"))
				.header("Origin", origin)
				.build());
	}

	private HttpResponse<String> send(HttpRequest request) throws Exception {
		try (HttpClient client = HttpClient.newHttpClient()) {
			return client.send(request, BodyHandlers.ofString());
		}
	}
}
