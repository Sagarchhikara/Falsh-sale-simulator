package com.flashsale.race;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;

import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flashsale.catalog.CatalogService;
import com.flashsale.catalog.Strategy;
import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;
import com.flashsale.race.Race.Attempt;
import com.flashsale.race.Race.Side;
import com.flashsale.reservation.Reservation;
import com.flashsale.reservation.ReservationService;

import tools.jackson.databind.json.JsonMapper;

/** Runs the public race: the same 100 buyers want 10 units, once with NAIVE and once with ATOMIC. */
@Service
class RaceService {

	private static final int BUYERS = 100;
	private static final int UNITS = 10;
	private static final int HOLD_SECONDS = 900;
	private static final int CONNECTIONS = 10;

	private record Buyer(int number, UUID id) {
	}

	private final JdbcClient jdbc;
	private final CatalogService catalog;
	private final JsonMapper json;
	private final RateLimit rateLimit = new RateLimit();

	/** Races have their own connections, so shoppers never wait for them. */
	private final HikariDataSource pool = new HikariDataSource();
	private final ReservationService reservations;

	RaceService(JdbcClient jdbc, CatalogService catalog, JsonMapper json, JdbcConnectionDetails database) {
		this.jdbc = jdbc;
		this.catalog = catalog;
		this.json = json;
		pool.setPoolName("race");
		pool.setJdbcUrl(database.getJdbcUrl());
		pool.setUsername(database.getUsername());
		pool.setPassword(database.getPassword());
		pool.setMaximumPoolSize(CONNECTIONS);
		pool.setMinimumIdle(0);
		this.reservations = new ReservationService(pool, Set.of("RACE"));
	}

	Race run(String visitorAddress) {
		rateLimit.check(visitorAddress);
		UUID raceId = claimRace();
		try {
			rateLimit.count(visitorAddress);
			openConnections();
			List<Buyer> buyers = new ArrayList<>(buyers());
			Collections.shuffle(buyers);
			Race race = new Race(raceId, BUYERS, UNITS,
					List.of(runSide(Strategy.NAIVE, buyers), runSide(Strategy.ATOMIC, buyers)));
			jdbc.sql("UPDATE races SET result = CAST(:result AS jsonb) WHERE id = :id")
					.param("result", json.writeValueAsString(race))
					.param("id", raceId)
					.update();
			return race;
		}
		catch (RuntimeException e) {
			jdbc.sql("DELETE FROM races WHERE id = :id").param("id", raceId).update();
			throw e;
		}
	}

	/** The one_running_race index lets only one visitor insert a race without a result. */
	private UUID claimRace() {
		jdbc.sql("DELETE FROM races WHERE result IS NULL AND created_at < now() - interval '1 minute'").update();
		UUID raceId = UUID.randomUUID();
		int claimed = jdbc.sql("""
				INSERT INTO races (id, buyers, units) VALUES (:id, :buyers, :units) ON CONFLICT DO NOTHING
				""")
				.param("id", raceId)
				.param("buyers", BUYERS)
				.param("units", UNITS)
				.update();
		if (claimed == 0) {
			throw new ApiException(ErrorCode.RACE_BUSY, "Another race is running.");
		}
		return raceId;
	}

	/** Without this, the first race after a quiet time would start on one or two connections and barely oversell. */
	private void openConnections() {
		List<Connection> open = new ArrayList<>();
		try {
			try {
				for (int i = 0; i < CONNECTIONS; i++) {
					open.add(pool.getConnection());
				}
			}
			finally {
				for (Connection connection : open) {
					connection.close(); // gives it back to the pool, still open
				}
			}
		}
		catch (SQLException e) {
			throw new IllegalStateException("The race can't reach the database", e);
		}
	}

	private List<Buyer> buyers() {
		return jdbc.sql("""
				SELECT n AS number, u.id
				FROM generate_series(1, :buyers) n
				JOIN users u ON u.email = 'race-' || n || '@race.invalid'
				""")
				.param("buyers", BUYERS)
				.query(Buyer.class)
				.list();
	}

	private Side runSide(Strategy strategy, List<Buyer> buyers) {
		UUID saleId = catalog.createTestSale("RACE", strategy, UNITS, HOLD_SECONDS);
		List<Attempt> attempts = attemptTogether(saleId, buyers);
		int recorded = (int) attempts.stream().filter(attempt -> attempt.unit() != null).count();
		int orders = jdbc.sql("SELECT count(*) FROM orders WHERE sale_id = :saleId")
				.param("saleId", saleId)
				.query(Integer.class)
				.single();
		if (orders != recorded) {
			throw new IllegalStateException("The database has " + orders + " orders but the race recorded " + recorded);
		}
		return new Side(strategy.name(), orders, Math.max(0, orders - UNITS), attempts.getLast().atMs(), attempts);
	}

	/** All threads wait at a gate that opens for everyone at once. Returns the attempts in the order they finished. */
	private List<Attempt> attemptTogether(UUID saleId, List<Buyer> buyers) {
		var gate = new CountDownLatch(1);
		var start = new long[1];
		// Threads add themselves when they finish. Sorting by atMs would mix up attempts within one millisecond.
		Queue<Attempt> finished = new ConcurrentLinkedQueue<>();
		try (ExecutorService threads = Executors.newFixedThreadPool(BUYERS)) {
			List<Future<?>> running = new ArrayList<>();
			for (Buyer buyer : buyers) {
				running.add(threads.submit(() -> {
					gate.await();
					Integer unit = attempt(saleId, buyer);
					long atMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start[0]);
					return finished.add(new Attempt(buyer.number(), unit == null ? "SOLD_OUT" : "RESERVED", unit, atMs));
				}));
			}
			start[0] = System.nanoTime();
			gate.countDown();
			for (Future<?> attempt : running) {
				attempt.get();
			}
			return List.copyOf(finished);
		}
		catch (ExecutionException e) {
			throw new IllegalStateException("A race buyer failed", e.getCause());
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

	/** Returns the unit this buyer was sold, or null for "sold out". */
	private Integer attempt(UUID saleId, Buyer buyer) {
		try {
			Reservation reservation = reservations.reserve(saleId, buyer.id(), UUID.randomUUID());
			return reservation.unitNumber();
		}
		catch (ApiException e) {
			if (e.code() == ErrorCode.SOLD_OUT) {
				return null;
			}
			throw e;
		}
	}

	Optional<String> latest() {
		return jdbc.sql("SELECT result FROM races WHERE result IS NOT NULL ORDER BY created_at DESC LIMIT 1").query(String.class).optional();
	}

	Optional<String> byId(UUID id) {
		return jdbc.sql("SELECT result FROM races WHERE id = :id AND result IS NOT NULL").param("id", id).query(String.class).optional();
	}

	/** Saved results stay, because share links need them. */
	@Scheduled(fixedDelay = 1, timeUnit = TimeUnit.HOURS)
	@Transactional
	void deleteOldRaceSales() {
		List<UUID> old = jdbc.sql("""
				SELECT id FROM sales WHERE purpose = 'RACE' AND created_at < now() - interval '1 hour'
				""")
				.query(UUID.class)
				.list();
		if (old.isEmpty()) {
			return;
		}
		jdbc.sql("DELETE FROM idempotency_keys WHERE sale_id IN (:old)").param("old", old).update();
		jdbc.sql("DELETE FROM orders WHERE sale_id IN (:old)").param("old", old).update();
		jdbc.sql("DELETE FROM sales WHERE id IN (:old)").param("old", old).update();
	}

	/** For tests, which all come from one address. */
	void resetRateLimit() {
		rateLimit.reset();
	}

	@PreDestroy
	void closePool() {
		pool.close();
	}
}
