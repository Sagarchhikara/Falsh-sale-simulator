package com.flashsale.loadtest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.flashsale.IntegrationTest;

class TestRunTest extends IntegrationTest {

	@Test
	void aNaiveRunShowsOversellingAndAnAtomicRunShowsNone() throws Exception {
		assertThat(run("NAIVE")).isPositive();
		assertThat(run("ATOMIC")).isZero();
	}

	@Test
	void aBuyerCannotReachTheTools() {
		String buyer = newBuyerToken();
		assertThat(get("/api/admin/metrics/live", buyer).status()).isEqualTo(403);
		assertThat(post("/api/admin/test-runs", buyer, Map.of()).status()).isEqualTo(403);
	}

	@Test
	void badRunsAreRefused() {
		String admin = adminToken();
		assertThat(post("/api/admin/test-runs", admin,
				Map.of("scenario", "rush", "strategy", "ATOMIC", "buyers", 10001, "stock", 100, "holdSeconds", 300)).status()).isEqualTo(400);
		assertThat(get("/api/admin/test-runs/" + UUID.randomUUID(), admin).status()).isEqualTo(404);
	}

	/** Returns how many units were oversold. */
	private int run(String strategy) throws Exception {
		String admin = adminToken();
		Reply started = post("/api/admin/test-runs", admin,
				Map.of("scenario", "rush", "strategy", strategy, "buyers", 300, "stock", 100, "holdSeconds", 300));
		assertThat(started.status()).isEqualTo(201);
		assertThat(started.body().path("tokens").size()).isEqualTo(300);
		UUID sale = UUID.fromString(started.text("saleId"));
		String path = "/api/admin/test-runs/" + started.text("id");

		together(300, i -> reserve(sale, started.body().path("tokens").get(i).asString(), UUID.randomUUID()));

		await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
			Reply live = get("/api/admin/metrics/live", admin);
			assertThat(live.body().path("activeRun").path("id").asString()).isEqualTo(started.text("id"));
			assertThat(live.body().path("samples").valueStream().mapToInt(s -> s.path("reserved").asInt()).sum())
					.isGreaterThanOrEqualTo(100);
			// Under NAIVE, all 300 can be told they got one of the 100 units.
			if (strategy.equals("ATOMIC")) {
				assertThat(live.body().path("samples").valueStream().mapToInt(s -> s.path("soldOut").asInt()).sum())
						.isPositive();
			}
		});

		Reply finished = post(path + "/finish", admin, Map.of("requestsPerSecond", 12.5));
		assertThat(finished.status()).isEqualTo(200);
		assertThat(finished.body().path("summary").path("requestsPerSecond").asDouble()).isEqualTo(12.5);
		assertThat(finished.body().path("samples").size()).isPositive();
		assertThat(post(path + "/finish", admin, Map.of()).status()).isEqualTo(409);
		assertThat(get("/api/admin/metrics/live", admin).body().path("activeRun").isNull()).isTrue();
		assertThat(get("/api/admin/test-runs", admin).body().toString()).contains(started.text("id"));
		return get(path, admin).body().path("oversoldBy").asInt(-1);
	}
}
