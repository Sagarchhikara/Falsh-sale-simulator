package com.flashsale.reservation;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.flashsale.IntegrationTest;

class ReservationTest extends IntegrationTest {

	@Test
	void naiveSellsMoreUnitsThanExist() throws Exception {
		UUID sale = openSale("NAIVE", 100);

		assertThat(reservedBy1000Buyers(sale)).isGreaterThan(100);
		assertThat(orders(sale)).isGreaterThan(100);
	}

	@ParameterizedTest
	@ValueSource(strings = { "ROW_LOCK", "ATOMIC" })
	void aThousandBuyersGetExactlyAHundredUnits(String strategy) throws Exception {
		UUID sale = openSale(strategy, 100);

		assertThat(reservedBy1000Buyers(sale)).isEqualTo(100);
		assertThat(orders(sale)).isEqualTo(100);
		assertThat(availableStock(sale)).isZero();
		assertThat(stockDifference(sale)).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "ROW_LOCK", "ATOMIC" })
	void oneBuyerWithTwoRequestIdsGetsOneOrder(String strategy) throws Exception {
		UUID sale = openSale(strategy, 10);
		String buyer = newBuyerToken();

		List<Reply> replies = together(2, i -> reserve(sale, buyer, UUID.randomUUID()));

		Reply won = replies.stream().filter(reply -> reply.status() == 201).findFirst().orElseThrow();
		Reply lost = replies.stream().filter(reply -> reply.status() == 409).findFirst().orElseThrow();
		assertThat(lost.text("code")).isEqualTo("ALREADY_ORDERED");
		assertThat(lost.text("orderId")).isEqualTo(won.text("orderId"));
		assertThat(orders(sale)).isEqualTo(1);
		assertThat(availableStock(sale)).isEqualTo(9);
	}

	/** With 1 unit, a careless retry would hear "sold out" because its own twin took the last one. */
	@ParameterizedTest
	@ValueSource(strings = { "ROW_LOCK", "ATOMIC" })
	void theSameRequestSentFiveTimesGivesTheSameOrder(String strategy) throws Exception {
		for (int round = 0; round < 20; round++) {
			UUID sale = openSale(strategy, 1);
			String buyer = newBuyerToken();
			UUID key = UUID.randomUUID();

			List<Reply> replies = together(5, i -> reserve(sale, buyer, key));

			assertThat(replies).extracting(Reply::status).containsOnlyOnce(201).containsOnly(200, 201);
			assertThat(replies).extracting(reply -> reply.text("orderId")).containsOnly(replies.get(0).text("orderId"));
			assertThat(orders(sale)).isEqualTo(1);
		}
	}

	@Test
	void aKeyCannotBeUsedForAnotherSale() {
		String buyer = newBuyerToken();
		UUID key = UUID.randomUUID();
		reserve(openSale("ATOMIC", 5), buyer, key);

		Reply reused = reserve(openSale("ATOMIC", 5), buyer, key);

		assertThat(reused.status()).isEqualTo(422);
		assertThat(reused.text("code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
	}

	@Test
	void aFailedAttemptIsNotStoredSoTheSameKeyCanSucceedLater() {
		UUID sale = openSale("ATOMIC", 1);
		UUID key = UUID.randomUUID();
		String buyer = newBuyerToken();
		change(sale, "available_stock = 0");
		assertThat(reserve(sale, buyer, key).text("code")).isEqualTo("SOLD_OUT");

		change(sale, "available_stock = 1");

		assertThat(reserve(sale, buyer, key).status()).isEqualTo(201);
	}

	@Test
	void aSaleThatIsNotOpenIsRefusedByTheServer() {
		for (String closed : List.of("starts_at = now() + interval '1 minute'",
				"ends_at = now() - interval '1 second'", "status = 'PAUSED'", "status = 'ENDED'")) {
			UUID sale = openSale("ATOMIC", 5);
			change(sale, closed);

			Reply reply = reserve(sale, newBuyerToken(), UUID.randomUUID());

			assertThat(reply.status()).as(closed).isEqualTo(409);
			assertThat(reply.text("code")).isEqualTo("SALE_NOT_OPEN");
			assertThat(orders(sale)).isZero();
		}
		for (String hidden : List.of("status = 'DRAFT'", "purpose = 'RACE'")) {
			UUID sale = openSale("ATOMIC", 5);
			change(sale, hidden);
			assertThat(reserve(sale, newBuyerToken(), UUID.randomUUID()).status()).as(hidden).isEqualTo(404);
		}
	}

	@Test
	void reservingNeedsABuyerAndAKey() {
		String path = "/api/sales/" + openSale("ATOMIC", 5) + "/reserve";

		assertThat(post(path, null, null).status()).isEqualTo(401);
		assertThat(post(path, adminToken(), null).status()).isEqualTo(403);
		assertThat(post(path, newBuyerToken(), null).status()).isEqualTo(400);
	}

	@Test
	void theAdminSeesTheStockOfASale() {
		UUID sale = openSale("ATOMIC", 5);
		hold(sale, newBuyerToken());

		Reply stats = get("/api/admin/sales/" + sale + "/stats", adminToken());

		assertThat(stats.status()).isEqualTo(200);
		for (var expected : Map.of("available", 4, "held", 1, "paid", 0, "expired", 0, "oversoldBy", 0).entrySet()) {
			assertThat(stats.body().path(expected.getKey()).asInt(-1)).as(expected.getKey()).isEqualTo(expected.getValue());
		}
	}

	private long reservedBy1000Buyers(UUID sale) throws Exception {
		List<String> buyers = IntStream.range(0, 1000).mapToObj(i -> newBuyerToken()).toList();
		List<Reply> replies = together(1000, i -> reserve(sale, buyers.get(i), UUID.randomUUID()));
		assertThat(replies).allMatch(reply -> reply.status() == 201 || reply.text("code").equals("SOLD_OUT"));
		return replies.stream().filter(reply -> reply.status() == 201).count();
	}

	private int orders(UUID sale) {
		return jdbc.sql("SELECT count(*) FROM orders WHERE sale_id = :id").param("id", sale).query(Integer.class).single();
	}

	private void change(UUID sale, String change) {
		String fixStart = change.startsWith("ends_at") ? ", starts_at = now() - interval '1 hour'" : "";
		jdbc.sql("UPDATE sales SET " + change + fixStart + " WHERE id = :id").param("id", sale).update();
	}
}
