package com.flashsale.reservation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.ArrayList;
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
