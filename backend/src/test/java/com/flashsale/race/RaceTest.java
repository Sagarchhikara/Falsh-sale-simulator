package com.flashsale.race;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.flashsale.IntegrationTest;

import tools.jackson.databind.JsonNode;

class RaceTest extends IntegrationTest {

	@Autowired
	private RaceService races;

	@BeforeEach
	void forgetEarlierRaces() {
		races.resetRateLimit();
	}

	@Test
	void fiftyRacesInARowAreCorrectOnTheFixedSideAndMatchTheDatabase() {
		for (int i = 0; i < 50; i++) {
			races.resetRateLimit();
			Reply race = post("/api/races", null, null);
			assertThat(race.status()).as(race.body().toString()).isEqualTo(201);
			JsonNode broken = race.body().path("sides").get(0);
			JsonNode fixed = race.body().path("sides").get(1);

			assertThat(broken.path("strategy").asString()).isEqualTo("NAIVE");
			assertThat(fixed.path("strategy").asString()).isEqualTo("ATOMIC");
			assertThat(fixed.path("orders").asInt()).isEqualTo(10);
			assertThat(fixed.path("oversoldBy").asInt()).isZero();
			Set<Integer> shelves = new HashSet<>();
			fixed.path("attempts").valueStream().filter(a -> a.path("result").asString().equals("RESERVED"))
					.forEach(a -> shelves.add(a.path("unit").asInt()));
			assertThat(shelves).containsExactlyInAnyOrder(1, 2, 3, 4, 5, 6, 7, 8, 9, 10);

			for (JsonNode side : List.of(broken, fixed)) {
				assertThat(side.path("attempts").size()).isEqualTo(100);
				long reserved = side.path("attempts").valueStream()
						.filter(a -> a.path("result").asString().equals("RESERVED")).count();
				assertThat(side.path("orders").asLong()).isEqualTo(reserved);
				assertThat(side.path("oversoldBy").asLong()).isEqualTo(Math.max(0, reserved - 10));
			}
			// The two newest race sales are this race's.
			List<Integer> saved = jdbc.sql("""
					SELECT (SELECT count(*) FROM orders o WHERE o.sale_id = s.id) FROM sales s
					WHERE s.purpose = 'RACE' ORDER BY s.strategy = 'NAIVE' DESC, s.created_at DESC
					""").query(Integer.class).list();
			assertThat(saved).contains(broken.path("orders").asInt(), 10);
		}
	}

	@Test
	void aSavedRaceCanBeReplayedByAnyone() {
		Reply race = post("/api/races", null, null);

		assertThat(get("/api/races/" + race.text("id"), null).body()).isEqualTo(race.body());
		assertThat(get("/api/races/latest", null).text("id")).isEqualTo(race.text("id"));
		assertThat(get("/api/races/" + UUID.randomUUID(), null).status()).isEqualTo(404);
	}

	@Test
	void onlyOneRaceRunsAtATime() throws Exception {
		List<Reply> replies = together(3, i -> post("/api/races", null, null));

		assertThat(replies).extracting(Reply::status).contains(201).containsOnly(201, 409);
		assertThat(replies).filteredOn(reply -> reply.status() == 409).isNotEmpty()
				.allMatch(reply -> reply.text("code").equals("RACE_BUSY"));
	}

	@Test
	void theSixthRaceWithinAMinuteMustWait() {
		for (int i = 0; i < 5; i++) {
			assertThat(post("/api/races", null, null).status()).isEqualTo(201);
		}

		Reply sixth = post("/api/races", null, null);

		assertThat(sixth.status()).isEqualTo(429);
		assertThat(sixth.text("code")).isEqualTo("RATE_LIMITED");
		assertThat(sixth.body().path("retryAfterSeconds").asInt()).isBetween(1, 60);
	}

	@Test
	void theCleanupRemovesOldRaceSalesAndKeepsTheResults() {
		Reply race = post("/api/races", null, null);
		UUID newest = jdbc.sql("SELECT id FROM sales WHERE purpose = 'RACE' ORDER BY created_at DESC LIMIT 1")
				.query(UUID.class).single();
		assertThat(get("/api/admin/sales", adminToken()).body().toString()).doesNotContain(newest.toString());
		jdbc.sql("UPDATE sales SET created_at = now() - interval '2 hours' WHERE purpose = 'RACE' AND id <> :id")
				.param("id", newest).update();
		int shopSales = jdbc.sql("SELECT count(*) FROM sales WHERE purpose <> 'RACE'").query(Integer.class).single();

		races.deleteOldRaceSales();

		assertThat(jdbc.sql("SELECT id FROM sales WHERE purpose = 'RACE'").query(UUID.class).list())
				.containsExactly(newest);
		assertThat(jdbc.sql("SELECT count(*) FROM sales WHERE purpose <> 'RACE'").query(Integer.class).single())
				.isEqualTo(shopSales);
		assertThat(get("/api/races/" + race.text("id"), null).status()).isEqualTo(200);
	}
}
