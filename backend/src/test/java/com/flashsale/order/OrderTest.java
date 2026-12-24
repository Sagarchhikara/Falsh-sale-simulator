package com.flashsale.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.flashsale.IntegrationTest;

class OrderTest extends IntegrationTest {

	@Test
	void anOverdueHoldExpiresReturnsItsUnitOnceAndTheBuyerMayTryAgain() throws Exception {
		UUID sale = openSale("ATOMIC", 3);
		String buyer = newBuyerToken();
		UUID order = hold(sale, buyer);
		assertThat(availableStock(sale)).isEqualTo(2);

		makeOverdue(order);

		awaitStatus(order, buyer, "EXPIRED");
		Thread.sleep(2500); // two more runs of the job must not return the unit again
		assertThat(availableStock(sale)).isEqualTo(3);
		hold(sale, buyer);
		assertThat(stockDifference(sale)).isZero();
	}

	@Test
	void theJobHandlesMoreThanOneBatchAndSkipsNaiveAndRaceSales() {
		UUID sale = openSale("ATOMIC", 250);
		UUID naive = openSale("NAIVE", 5);
		UUID race = openSale("ATOMIC", 5);
		for (UUID id : List.of(sale, naive, race)) {
			jdbc.sql("""
					WITH buyers AS (
					  INSERT INTO users (email, password_hash, role)
					  SELECT gen_random_uuid() || '@example.com', '!', 'BUYER' FROM generate_series(1, :count) RETURNING id
					)
					INSERT INTO orders (id, sale_id, user_id, status, price_paise, expires_at)
					SELECT gen_random_uuid(), :sale, id, 'RESERVED', 1, now() + interval '1 hour' FROM buyers
					""").param("sale", id).param("count", id.equals(sale) ? 250 : 5).update();
		}
		jdbc.sql("UPDATE sales SET available_stock = 0, purpose = CASE WHEN id = :race THEN 'RACE' ELSE purpose END "
				+ "WHERE id IN (:all)").param("race", race).param("all", List.of(sale, naive, race)).update();
		jdbc.sql("UPDATE orders SET expires_at = now() WHERE sale_id IN (:all)")
				.param("all", List.of(sale, naive, race)).update();

		await().atMost(Duration.ofSeconds(5)).until(() -> availableStock(sale) == 250);
		assertThat(availableStock(naive)).isZero();
		assertThat(availableStock(race)).isZero();
	}

	@Test
	void cancellingFiveTimesAtOnceReturnsTheUnitOnce() throws Exception {
		UUID sale = openSale("ATOMIC", 3);
		String buyer = newBuyerToken();
		UUID order = hold(sale, buyer);

		List<Reply> replies = together(5, i -> post("/api/orders/" + order + "/cancel", buyer, null));

		assertThat(replies).extracting(Reply::status).containsOnlyOnce(200).containsOnly(200, 409);
		assertThat(availableStock(sale)).isEqualTo(3);
		hold(sale, buyer);
	}

	@Test
	void aPaidOrderCannotBeCancelled() {
		UUID sale = openSale("ATOMIC", 3);
		String buyer = newBuyerToken();
		UUID order = hold(sale, buyer);
		jdbc.sql("UPDATE orders SET status = 'PAID', paid_at = now() WHERE id = :id").param("id", order).update();

		assertThat(post("/api/orders/" + order + "/cancel", buyer, null).text("code"))
				.isEqualTo("ORDER_NOT_CANCELLABLE");
		assertThat(availableStock(sale)).isEqualTo(2);
	}

	/** Reserving and cancelling both need the sale row and the buyer's order row. Opposite orders would deadlock. */
	@ParameterizedTest
	@ValueSource(strings = { "ROW_LOCK", "ATOMIC" })
	void reservingWhileTheOldHoldIsReleasedNeverDeadlocks(String strategy) throws Exception {
		UUID sale = openSale(strategy, 1000);
		for (int round = 0; round < 15; round++) {
			List<String> buyers = java.util.stream.IntStream.range(0, 10).mapToObj(i -> newBuyerToken()).toList();
			List<UUID> orders = buyers.stream().map(buyer -> hold(sale, buyer)).toList();

			List<Reply> replies = together(20, i -> i % 2 == 0
					? post("/api/orders/" + orders.get(i / 2) + "/cancel", buyers.get(i / 2), null)
					: reserve(sale, buyers.get(i / 2), UUID.randomUUID()));

			assertThat(replies).extracting(Reply::status).doesNotContain(500);
		}
		assertThat(stockDifference(sale)).isZero();
	}

	@Test
	void buyersSeeOnlyTheirOwnOrdersNewestFirst() {
		String buyer = newBuyerToken();
		String stranger = newBuyerToken();
		UUID firstSale = openSale("ATOMIC", 5);
		UUID first = hold(firstSale, buyer);
		UUID second = hold(openSale("ATOMIC", 5), buyer);
		hold(firstSale, stranger);

		Reply list = get("/api/orders", buyer);
		assertThat(list.body().path("orders")).extracting(order -> order.path("id").asString())
				.containsExactly(second.toString(), first.toString());
		assertThat(get("/api/orders?saleId=" + firstSale, buyer).body().path("orders"))
				.extracting(order -> order.path("id").asString()).containsExactly(first.toString());

		assertThat(get("/api/orders/" + first, buyer).text("productName")).isEqualTo("Keyboard");
		assertThat(get("/api/orders/" + first, stranger).status()).isEqualTo(404);
		assertThat(post("/api/orders/" + first + "/cancel", stranger, null).status()).isEqualTo(404);
		assertThat(get("/api/orders", null).status()).isEqualTo(401);
	}

	@Test
	void ordersComeTwentyPerPage() {
		String buyer = newBuyerToken();
		for (int i = 0; i < 21; i++) {
			hold(openSale("ATOMIC", 1), buyer);
		}

		Reply first = get("/api/orders", buyer);
		Reply second = get("/api/orders?page=1", buyer);

		assertThat(first.body().path("orders").size()).isEqualTo(20);
		assertThat(first.body().path("hasMore").asBoolean()).isTrue();
		assertThat(second.body().path("orders").size()).isEqualTo(1);
		assertThat(second.body().path("hasMore").asBoolean()).isFalse();
		assertThat(get("/api/orders?page=-1", buyer).status()).isEqualTo(400);
	}

	private void makeOverdue(UUID order) {
		jdbc.sql("UPDATE orders SET expires_at = now() WHERE id = :id").param("id", order).update();
	}

	private void awaitStatus(UUID order, String buyer, String status) {
		await().atMost(Duration.ofSeconds(5)).untilAsserted(
				() -> assertThat(get("/api/orders/" + order, buyer).text("status")).isEqualTo(status));
	}
}
