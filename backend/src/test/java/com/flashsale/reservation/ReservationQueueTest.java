package com.flashsale.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import com.flashsale.IntegrationTest;
import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;
import com.flashsale.reservation.ReservationService.Request;

class ReservationQueueTest extends IntegrationTest {

	@Autowired
	private OptionalRedis optionalRedis;

	@Autowired
	private ReservationService reservations;

	@Autowired
	private StringRedisTemplate redis;

	@Autowired
	private DataSource pool;

	@BeforeEach
	void aWorkingRedis() {
		await().until(this::redisIsUp);
	}

	/** The database is locked, so only the queue can take the requests. Later they are served first come, first served. */
	@Test
	void requestsAreAcceptedAtOnceAndServedInOrder() throws Exception {
		UUID sale = openSale("QUEUE", 3);
		hold(sale, newBuyerToken());
		List<String> buyers = buyers(5);
		List<Reply> accepted = new ArrayList<>();

		try (var blocker = pool.getConnection(); var statement = blocker.createStatement()) {
			blocker.setAutoCommit(false);
			statement.execute("LOCK TABLE sales, orders, idempotency_keys");
			for (String buyer : buyers) {
				accepted.add(CompletableFuture.supplyAsync(() -> pressBuy(sale, buyer, UUID.randomUUID())).get(3, TimeUnit.SECONDS));
			}
			assertThat(accepted).extracting(Reply::status).containsOnly(202);
			assertThat(ticket(accepted.get(4), buyers.get(4)).status()).as("still waiting").isEqualTo(202);
			blocker.rollback();
		}

		assertThat(IntStream.range(0, 5).mapToObj(i -> answer(accepted.get(i), buyers.get(i))).toList())
				.extracting(reply -> reply.status() == 201 ? "RESERVED" : reply.text("code"))
				.containsExactly("RESERVED", "RESERVED", "SOLD_OUT", "SOLD_OUT", "SOLD_OUT");
	}

	@Test
	void waitingRequestsAreSavedInOneTransaction() throws Exception {
		UUID sale = openSale("QUEUE", 41);
		List<Press> presses = buyers(41).stream().map(buyer -> new Press(buyer, UUID.randomUUID())).toList();

		assertThat(inOneBatch(sale, presses)).extracting(Reply::status).containsOnly(201);

		assertThat(transactions(sale)).as("the first request alone, then all others").isEqualTo(2);
		assertThat(stockDifference(sale)).isZero();
	}

	/** Every way a request can end, with requests in one batch that depend on each other. */
	@Test
	void aBatchAnswersLikeOneRequestAfterTheOther() throws Exception {
		UUID alone = openSale("ATOMIC", 3);
		UUID batched = openSale("QUEUE", 3);

		List<Reply> expected = everyKindOfRequest().stream().map(press -> reserve(alone, press.buyer(), press.key())).toList();
		List<Reply> actual = inOneBatch(batched, everyKindOfRequest());

		assertThat(summary(actual)).containsExactly("201", "201", "200", "ALREADY_ORDERED", "IDEMPOTENCY_KEY_REUSED",
				"201", "SOLD_OUT", "200", "SOLD_OUT").isEqualTo(summary(expected));
		assertThat(actual.get(2).text("orderId")).isEqualTo(actual.get(1).text("orderId"));
		assertThat(actual.get(3).text("orderId")).isEqualTo(actual.get(1).text("orderId"));
		assertThat(actual.get(7).text("orderId")).isEqualTo(actual.get(1).text("orderId"));
		assertThat(stockDifference(batched)).isZero();
		assertThat(transactions(batched)).as("the batch wasn't split up").isEqualTo(2);
	}

	/** A request for another sale in the middle of a batch keeps its place, so it claims its key first. */
	@Test
	void requestsForDifferentSalesKeepTheirOrder() throws Exception {
		UUID first = openSale("QUEUE", 3);
		UUID second = openSale("QUEUE", 3);
		String anna = newBuyerToken();
		String ben = newBuyerToken();
		UUID annasKey = UUID.randomUUID();
		List<Reply> accepted = new ArrayList<>();
		try (var blocker = pool.getConnection(); var statement = blocker.createStatement()) {
			blocker.setAutoCommit(false);
			statement.execute("LOCK TABLE idempotency_keys");
			accepted.add(pressBuy(first, newBuyerToken(), UUID.randomUUID()));
			awaitTheWorkerWaitsForTheLock();
			accepted.add(pressBuy(first, ben, UUID.randomUUID()));
			accepted.add(pressBuy(second, anna, annasKey));
			accepted.add(pressBuy(first, anna, annasKey));
			blocker.rollback();
		}

		assertThat(answer(accepted.get(1), ben).status()).isEqualTo(201);
		assertThat(answer(accepted.get(2), anna).status()).as("the earlier request keeps the key").isEqualTo(201);
		assertThat(answer(accepted.get(3), anna).text("code")).isEqualTo("IDEMPOTENCY_KEY_REUSED");
		assertThat(orders(second)).isEqualTo(1);
	}

	@Test
	void oneFailingRequestChangesNothingForTheOthersInItsBatch() throws Exception {
		UUID sale = openSale("QUEUE", 20);
		List<Press> presses = buyers(20).stream().map(buyer -> new Press(buyer, UUID.randomUUID())).toList();
		UUID missing = userId(presses.get(10).buyer());
		jdbc.sql("DELETE FROM users WHERE id = :id").param("id", missing).update();

		List<Reply> accepted = pressWhileTheWorkerWaits(sale, presses);

		for (int i = 0; i < 20; i++) {
			if (i != 10) {
				assertThat(answer(accepted.get(i), presses.get(i).buyer()).status()).as("request " + i).isEqualTo(201);
			}
		}
		assertThat(ticket(accepted.get(10), presses.get(10).buyer()).status()).as("still waiting").isEqualTo(202);
		assertThat(orders(sale)).isEqualTo(19);
		assertThat(stockDifference(sale)).isZero();
		jdbc.sql("INSERT INTO users (id, email, password_hash, role) VALUES (:id, :id || '@example.com', '!', 'BUYER')")
				.param("id", missing).update();
		assertThat(answer(accepted.get(10), presses.get(10).buyer()).status()).isEqualTo(201);
	}

	/** When Redis dies, a buyer sends a request again that a worker already has, so a batch and a single request meet. */
	@Test
	void aRequestInABatchAndOnItsOwnNeverDeadlocks() throws Exception {
		List<UUID> buyers = buyers(40).stream().map(IntegrationTest::userId).toList();
		for (int round = 0; round < 20; round++) {
			UUID sale = openSale("QUEUE", 30);
			List<Request> requests = buyers.stream().map(buyer -> new Request(buyer, UUID.randomUUID())).toList();
			together(84, i -> {
				if (i % 21 == 0) {
					List<Request> shuffled = new ArrayList<>(requests);
					Collections.shuffle(shuffled);
					reservations.reserveAll(sale, shuffled);
				}
				else {
					reserveOrHearSoldOut(sale, requests.get(i % 40));
				}
				return null;
			});
			assertThat(orders(sale)).isEqualTo(30);
			assertThat(stockDifference(sale)).isZero();
		}
	}

	@Test
	void aWorkerThatDiesLosesNoRequest() {
		UUID sale = openSale("QUEUE", 20);
		List<String> buyers = buyers(30);
		List<UUID> keys = buyers.stream().map(buyer -> UUID.randomUUID()).toList();
		List<String> tickets = takenByADeadWorker(sale, buyers, keys);
		// It had saved these orders, but died before it could say so. Their second delivery must change nothing.
		for (int i = 0; i < 10; i++) {
			reservations.reserve(sale, userId(buyers.get(i)), keys.get(i));
		}

		List<Reply> replies = new ArrayList<>();
		for (int i = 0; i < 30; i++) {
			replies.add(answer(tickets.get(i), buyers.get(i)));
		}

		assertThat(replies.subList(0, 10)).extracting(Reply::status).containsOnly(200);
		assertThat(replies.subList(10, 30)).extracting(Reply::status).containsOnly(201, 409);
		assertThat(replies).filteredOn(reply -> reply.status() < 300).hasSize(20);
		assertThat(orders(sale)).isEqualTo(20);
		assertThat(stockDifference(sale)).isZero();
	}

	/** Here the buyer's row is missing for a while. Any other technical problem is handled the same way. */
	@Test
	void aRequestThatFailsForATechnicalReasonIsTriedAgain() {
		UUID sale = openSale("QUEUE", 1);
		String buyer = newBuyerToken();
		jdbc.sql("DELETE FROM users WHERE id = :id").param("id", userId(buyer)).update();
		Reply accepted = pressBuy(sale, buyer, UUID.randomUUID());
		pause(500);
		assertThat(ticket(accepted, buyer).status()).isEqualTo(202);

		jdbc.sql("INSERT INTO users (id, email, password_hash, role) VALUES (:id, :id || '@example.com', '!', 'BUYER')")
				.param("id", userId(buyer)).update();

		assertThat(answer(accepted, buyer).status()).isEqualTo(201);
	}

	@Test
	void stoppingRedisDuringARushNeverOversells() throws Exception {
		UUID sale = openSale("QUEUE", 500);
		List<String> buyers = buyers(1000);
		var soldAtTheStop = CompletableFuture.supplyAsync(() -> {
			await().pollInterval(Duration.ofMillis(5)).until(() -> orders(sale) > 100);
			killRedis();
			return orders(sale);
		});
		try {
			List<Reply> replies = together(1000, i -> {
				pause(i * 2);
				return reserve(sale, buyers.get(i), UUID.randomUUID());
			});

			assertThat(soldAtTheStop.get()).as("Redis stopped in the middle of the rush").isBetween(100, 499);
			assertThat(redisIsUp()).isFalse();
			assertThat(replies).allMatch(reply -> reply.status() < 300 || reply.text("code").equals("SOLD_OUT"));
			assertThat(replies).filteredOn(reply -> reply.status() < 300).hasSize(500);
			assertThat(orders(sale)).isEqualTo(500);
			assertThat(stockDifference(sale)).isZero();
		}
		finally {
			startRedis();
		}

		// Redis comes back empty, and the worker sets the queue up again.
		await().atMost(Duration.ofSeconds(45)).until(this::redisIsUp);
		UUID next = openSale("QUEUE", 1);
		assertThat(pressBuy(next, buyers.get(0), UUID.randomUUID()).status()).isEqualTo(202);
		assertThat(reserve(next, buyers.get(1), UUID.randomUUID()).text("code")).isEqualTo("SOLD_OUT");
	}

	@Test
	void aTicketWorksOnlyForItsBuyer() {
		UUID sale = openSale("QUEUE", 1);
		String buyer = newBuyerToken();
		Reply accepted = pressBuy(sale, buyer, UUID.randomUUID());
		assertThat(answer(accepted, buyer).status()).isEqualTo(201);

		assertThat(ticket(accepted, newBuyerToken()).status()).isEqualTo(404);
		assertThat(get("/api/tickets/" + accepted.text("ticketId"), null).status()).isEqualTo(401);
		for (String wrong : List.of("1-1", "x", "-", "99999999999999999999999-0", "*")) {
			assertThat(get("/api/tickets/" + wrong, buyer).status()).as(wrong).isEqualTo(404);
		}
		assertThat(redisIsUp()).as("a wrong ticket must not look like a broken Redis").isTrue();
	}

	private void reserveOrHearSoldOut(UUID sale, Request request) {
		try {
			reservations.reserve(sale, request.userId(), request.key());
		}
		catch (ApiException e) {
			assertThat(e.code()).isEqualTo(ErrorCode.SOLD_OUT);
		}
	}

	private record Press(String buyer, UUID key) {
	}

	/** For a sale with 3 units. */
	private List<Press> everyKindOfRequest() {
		String anna = newBuyerToken();
		String ben = newBuyerToken();
		var annasFirst = new Press(anna, UUID.randomUUID());
		var annasSecond = new Press(anna, UUID.randomUUID());
		var bensOldKey = new Press(ben, UUID.randomUUID());
		reserve(openSale("ATOMIC", 1), ben, bensOldKey.key());
		return List.of(new Press(newBuyerToken(), UUID.randomUUID()), annasFirst, annasFirst, annasSecond, bensOldKey,
				new Press(newBuyerToken(), UUID.randomUUID()), new Press(newBuyerToken(), UUID.randomUUID()), annasFirst,
				annasSecond);
	}

	private List<Reply> inOneBatch(UUID sale, List<Press> presses) throws Exception {
		List<Reply> accepted = pressWhileTheWorkerWaits(sale, presses);
		return IntStream.range(0, presses.size()).mapToObj(i -> answer(accepted.get(i), presses.get(i).buyer())).toList();
	}

	/** The worker gets stuck on the first request. All others wait together, so they become its next batch. */
	private List<Reply> pressWhileTheWorkerWaits(UUID sale, List<Press> presses) throws Exception {
		List<Reply> accepted = new ArrayList<>();
		try (var blocker = pool.getConnection(); var statement = blocker.createStatement()) {
			blocker.setAutoCommit(false);
			statement.execute("LOCK TABLE idempotency_keys");
			for (Press press : presses) {
				accepted.add(pressBuy(sale, press.buyer(), press.key()));
				if (accepted.size() == 1) {
					awaitTheWorkerWaitsForTheLock();
				}
			}
			blocker.rollback();
		}
		return accepted;
	}

	/** The worker has taken the first request and its transaction waits for the table the test locked. */
	private void awaitTheWorkerWaitsForTheLock() {
		await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql("""
				SELECT count(*) FROM pg_locks WHERE relation = 'idempotency_keys'::regclass AND NOT granted
				""").query(Integer.class).single() > 0);
	}

	/** PostgreSQL writes the ID of the transaction that saved a row into its hidden column xmin. */
	private int transactions(UUID sale) {
		return jdbc.sql("SELECT count(DISTINCT xmin::text) FROM orders WHERE sale_id = :id").param("id", sale)
				.query(Integer.class).single();
	}

	private static List<String> summary(List<Reply> replies) {
		return replies.stream().map(reply -> reply.status() < 300 ? "" + reply.status() : reply.text("code")).toList();
	}

	private List<String> buyers(int count) {
		return IntStream.range(0, count).mapToObj(i -> newBuyerToken()).toList();
	}

	private boolean redisIsUp() {
		return optionalRedis.ask(r -> r.hasKey("any")).isPresent();
	}

	private Reply ticket(Reply accepted, String buyer) {
		return get("/api/tickets/" + accepted.text("ticketId"), buyer);
	}

	private Reply answer(Reply accepted, String buyer) {
		return answer(accepted.text("ticketId"), buyer);
	}

	/** A dead worker's requests are taken over after 10 to 15 seconds. */
	private Reply answer(String ticketId, String buyer) {
		return await().atMost(Duration.ofSeconds(25)).until(() -> get("/api/tickets/" + ticketId, buyer),
				reply -> reply.status() != 202);
	}

	/** Queues the requests and hands them to a worker that never answers, in one step, so the real one can't be faster. */
	private List<String> takenByADeadWorker(UUID sale, List<String> buyers, List<UUID> keys) {
		var script = RedisScript.of("""
				local tickets = {}
				for i = 1, #ARGV, 2 do
				  tickets[#tickets + 1] = redis.call('XADD', KEYS[1], '*', 'sale', KEYS[2], 'user', ARGV[i], 'key', ARGV[i + 1])
				end
				redis.call('XREADGROUP', 'GROUP', 'workers', 'dead', 'COUNT', #tickets, 'STREAMS', KEYS[1], '>')
				return tickets
				""", List.class);
		Object[] arguments = IntStream.range(0, buyers.size()).boxed()
				.flatMap(i -> java.util.stream.Stream.of(userId(buyers.get(i)).toString(), keys.get(i).toString())).toArray();
		List<?> tickets = redis.execute(script, List.of("reservations", sale.toString()), arguments);
		return tickets.stream().map(String::valueOf).toList();
	}
}
