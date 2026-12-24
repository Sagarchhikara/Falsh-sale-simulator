package com.flashsale.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import com.flashsale.IntegrationTest;
import com.flashsale.order.HoldEnded;

import tools.jackson.databind.json.JsonMapper;

class RedisGateTest extends IntegrationTest {

	@Autowired
	private OptionalRedis optionalRedis;

	@Autowired
	private ReservationService reservations;

	@Autowired
	private StringRedisTemplate redis;

	@Autowired
	@Qualifier("redis")
	private GenericContainer<?> container;

	@Autowired
	private DataSource pool;

	private RedisGate gate;

	/** Its own object, so that the application's scheduled check can't count as one of the test's two checks. */
	@BeforeEach
	void ownGateAndAWorkingRedis() {
		gate = new RedisGate(optionalRedis, reservations, jdbc);
		await().until(this::redisIsUp);
	}

	@Test
	void aSoldOutBuyerIsTurnedAwayWithoutTheDatabase() throws Exception {
		UUID sale = openSale("REDIS", 1);
		hold(sale, newBuyerToken());
		String late = newBuyerToken();

		try (var blocker = pool.getConnection(); var statement = blocker.createStatement()) {
			blocker.setAutoCommit(false);
			statement.execute("LOCK TABLE sales, orders, idempotency_keys");

			Reply reply = CompletableFuture.supplyAsync(() -> reserve(sale, late, UUID.randomUUID())).get(3, TimeUnit.SECONDS);

			assertThat(reply.text("code")).isEqualTo("SOLD_OUT");
		}
	}

	@Test
	void stoppingRedisDuringARushNeverOversells() throws Exception {
		UUID sale = openSale("REDIS", 500);
		List<String> buyers = IntStream.range(0, 1000).mapToObj(i -> newBuyerToken()).toList();
		var docker = container.getDockerClient();
		var listedAtTheStop = CompletableFuture.supplyAsync(() -> {
			await().pollInterval(Duration.ofMillis(5)).until(() -> listed(sale).size() > 100);
			int listed = listed(sale).size();
			docker.killContainerCmd(container.getContainerId()).exec();
			return listed;
		});
		try {
			List<Reply> replies = together(1000, i -> {
				pause(i * 2);
				return reserve(sale, buyers.get(i), UUID.randomUUID());
			});

			assertThat(listedAtTheStop.get()).as("Redis stopped in the middle of the rush").isBetween(100, 499);
			assertThat(redisIsUp()).isFalse();
			assertThat(replies).allMatch(reply -> reply.status() == 201 || reply.text("code").equals("SOLD_OUT"));
			assertThat(replies).filteredOn(reply -> reply.status() == 201).hasSize(500);
			assertThat(orders(sale)).isEqualTo(500);
			assertThat(stockDifference(sale)).isZero();
		}
		finally {
			docker.startContainerCmd(container.getContainerId()).exec();
		}

		// Redis comes back empty and learns from the database who has a unit.
		await().atMost(Duration.ofSeconds(45)).until(this::redisIsUp);
		gate.compareWithDatabase();
		gate.compareWithDatabase();
		assertThat(listed(sale)).isEqualTo(holders(sale)).hasSize(500);
	}

	@Test
	void whileRedisIsDownEveryBuyerIsAnsweredAtOnce() {
		UUID sale = openSale("REDIS", 100);
		List<String> buyers = IntStream.range(0, 40).mapToObj(i -> newBuyerToken()).toList();
		var docker = container.getDockerClient();
		docker.killContainerCmd(container.getContainerId()).exec();
		try {
			await().until(() -> !redisIsUp());
			for (String buyer : buyers) {
				long start = System.nanoTime();
				assertThat(reserve(sale, buyer, UUID.randomUUID()).status()).isEqualTo(201);
				assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(500));
				pause(100);
			}
		}
		finally {
			docker.startContainerCmd(container.getContainerId()).exec();
		}
	}

	@Test
	void aPlaceLeftBehindByACrashIsFreedByTheSecondCheck() {
		UUID sale = openSale("REDIS", 1);
		String buyer = newBuyerToken();
		// What a crash between the two steps leaves: Redis let someone in, but no order was saved.
		redis.opsForHash().put("gate:" + sale, UUID.randomUUID().toString(), UUID.randomUUID().toString());
		assertThat(reserve(sale, buyer, UUID.randomUUID()).text("code")).isEqualTo("SOLD_OUT");

		gate.compareWithDatabase();
		assertThat(listed(sale)).as("it could still be a request on its way").hasSize(1);

		gate.compareWithDatabase();
		assertThat(listed(sale)).isEmpty();
		hold(sale, buyer);
	}

	@Test
	void aBuyerMissingFromRedisIsListedByTheSecondCheck() {
		UUID sale = openSale("REDIS", 5);
		hold(sale, newBuyerToken());
		redis.delete("gate:" + sale);

		gate.compareWithDatabase();
		gate.compareWithDatabase();

		assertThat(listed(sale)).isEqualTo(holders(sale)).hasSize(1);
	}

	@Test
	void aCancelledOrExpiredHoldFreesItsPlace() {
		UUID sale = openSale("REDIS", 1);
		String first = newBuyerToken();
		String second = newBuyerToken();
		UUID firstOrder = hold(sale, first);
		assertThat(reserve(sale, second, UUID.randomUUID()).text("code")).isEqualTo("SOLD_OUT");

		post("/api/orders/" + firstOrder + "/cancel", first, null);
		UUID secondOrder = hold(sale, second);
		jdbc.sql("UPDATE orders SET expires_at = now() WHERE id = :id").param("id", secondOrder).update();

		await().atMost(Duration.ofSeconds(5)).until(() -> reserve(sale, first, UUID.randomUUID()).status() == 201);
		assertThat(listed(sale)).isEqualTo(holders(sale)).hasSize(1);
	}

	/** The buyer orders again before Redis hears that the first hold is over. The late news must not remove them. */
	@Test
	void lateNewsAboutAnOldHoldLeavesTheNewOneAlone() {
		UUID sale = openSale("REDIS", 1);
		String buyer = newBuyerToken();
		UUID oldKey = UUID.randomUUID();
		reserve(sale, buyer, oldKey);
		jdbc.sql("UPDATE orders SET status = 'EXPIRED' WHERE sale_id = :id").param("id", sale).update();
		jdbc.sql("UPDATE sales SET available_stock = 1 WHERE id = :id").param("id", sale).update();
		UUID newKey = UUID.randomUUID();
		assertThat(reserve(sale, buyer, newKey).status()).isEqualTo(201);

		gate.release(new HoldEnded(sale, userId(buyer), oldKey));

		assertThat(listed(sale)).isEqualTo(Map.of(userId(buyer).toString(), newKey.toString()));
		assertThat(reserve(sale, buyer, newKey).status()).isEqualTo(200);
	}

	@Test
	void aRefusedBuyerGivesThePlaceBack() {
		UUID sale = openSale("REDIS", 1);
		String buyer = newBuyerToken();
		UUID usedKey = UUID.randomUUID();
		reserve(openSale("ATOMIC", 1), buyer, usedKey);
		assertThat(reserve(sale, buyer, usedKey).status()).isEqualTo(422);
		jdbc.sql("UPDATE sales SET status = 'PAUSED' WHERE id = :id").param("id", sale).update();
		assertThat(reserve(sale, buyer, UUID.randomUUID()).text("code")).isEqualTo("SALE_NOT_OPEN");

		assertThat(listed(sale)).isEmpty();
	}

	/** Without care, one early buyer would fill the only place for a moment and the next would hear "sold out". */
	@Test
	void earlyBuyersNeverHearSoldOut() throws Exception {
		UUID sale = openSale("REDIS", 1);
		jdbc.sql("UPDATE sales SET starts_at = now() + interval '1 minute' WHERE id = :id").param("id", sale).update();
		List<String> buyers = IntStream.range(0, 50).mapToObj(i -> newBuyerToken()).toList();

		List<Reply> replies = together(50, i -> reserve(sale, buyers.get(i), UUID.randomUUID()));

		assertThat(replies).extracting(reply -> reply.text("code")).containsOnly("SALE_NOT_OPEN");
	}

	@Test
	void afterAnyMixOfActionsTwoChecksMakeBothListsEqual() throws Exception {
		UUID sale = openSale("REDIS", 20);
		List<String> buyers = IntStream.range(0, 60).mapToObj(i -> newBuyerToken()).toList();
		var random = new Random(42);
		List<Integer> chosen = random.ints(600, 0, 60).boxed().toList();
		List<Integer> actions = random.ints(600, 0, 3).boxed().toList();

		List<Reply> replies = together(600, i -> {
			String buyer = buyers.get(chosen.get(i));
			pause(i);
			if (actions.get(i) > 0) {
				return reserve(sale, buyer, UUID.randomUUID());
			}
			String order = get("/api/orders?saleId=" + sale, buyer).body().path("orders").path(0).path("id").asString();
			return post("/api/orders/" + (order.isEmpty() ? UUID.randomUUID() : order) + "/cancel", buyer, null);
		});

		assertThat(replies).extracting(Reply::status).doesNotContain(500);
		assertThat(stockDifference(sale)).isZero();
		gate.compareWithDatabase();
		gate.compareWithDatabase();
		assertThat(listed(sale)).isEqualTo(holders(sale)).isNotEmpty();
	}

	private boolean redisIsUp() {
		return optionalRedis.ask(r -> r.hasKey("any")).isPresent();
	}

	private Map<Object, Object> listed(UUID sale) {
		return redis.opsForHash().entries("gate:" + sale);
	}

	/** Buyer and request ID of every active order, as Redis should list them. */
	private Map<Object, Object> holders(UUID sale) {
		return jdbc.sql("""
				SELECT o.user_id, k.key FROM orders o JOIN idempotency_keys k ON k.order_id = o.id
				WHERE o.sale_id = :sale AND o.status IN ('RESERVED', 'PAID')
				""").param("sale", sale).query((row, n) -> Map.entry(row.getString(1), row.getString(2))).list().stream()
				.collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
	}

	private int orders(UUID sale) {
		return jdbc.sql("SELECT count(*) FROM orders WHERE sale_id = :id").param("id", sale).query(Integer.class).single();
	}

	private static UUID userId(String token) {
		byte[] claims = Base64.getUrlDecoder().decode(token.split("\\.")[1]);
		return UUID.fromString(JsonMapper.shared().readTree(claims).path("sub").asString());
	}

	private static void pause(int millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException e) {
			throw new IllegalStateException(e);
		}
	}
}
