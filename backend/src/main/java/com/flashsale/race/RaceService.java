package com.flashsale.race;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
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
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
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
	/** Any fixed number works, as long as nothing else in this database uses it. */
	private static final long RACE_LOCK = 7_223_001;

	private record Buyer(int number, UUID id) {
	}

	private final JdbcClient jdbc;
	private final CatalogService catalog;
	private final JsonMapper json;
	private final RateLimit rateLimit = new RateLimit();

	/** Races have their own connections, so shoppers never wait for them: 10 for the buyers and 1 for the lock. */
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
		pool.setMaximumPoolSize(11);
		pool.setMinimumIdle(0);
		this.reservations = new ReservationService(pool, Set.of("RACE"));
	}

	Race run(String visitorAddress) {
		rateLimit.check(visitorAddress);
		// PostgreSQL gives this lock to one connection at a time, and frees it even if the app crashes.
		try (Connection lock = pool.getConnection()) {
			JdbcClient locked = JdbcClient.create(new SingleConnectionDataSource(lock, true));
			if (!locked.sql("SELECT pg_try_advisory_lock(:lock)").param("lock", RACE_LOCK).query(Boolean.class).single()) {
				throw new ApiException(ErrorCode.RACE_BUSY, "Another race is running.");
			}
			try {
				rateLimit.count(visitorAddress);
				return runLocked();
			}
			finally {
				locked.sql("SELECT pg_advisory_unlock(:lock)").param("lock", RACE_LOCK).query(Boolean.class).single();
			}
		}
		catch (SQLException e) {
			throw new IllegalStateException("The race lock failed", e);
		}
	}

	private Race runLocked() {
		List<Buyer> buyers = new ArrayList<>(jdbc.sql("""
				SELECT n AS number, u.id
				FROM generate_series(1, :buyers) n
				JOIN users u ON u.email = 'race-' || n || '@race.invalid'
				""")
				.param("buyers", BUYERS)
				.query(Buyer.class)
				.list());
		Collections.shuffle(buyers);
		Race race = new Race(UUID.randomUUID(), BUYERS, UNITS,
				List.of(runSide(Strategy.NAIVE, buyers), runSide(Strategy.ATOMIC, buyers)));
		jdbc.sql("INSERT INTO races (id, buyers, units, result) VALUES (:id, :buyers, :units, CAST(:result AS jsonb))")
				.param("id", race.id())
				.param("buyers", BUYERS)
				.param("units", UNITS)
				.param("result", json.writeValueAsString(race))
				.update();
		return race;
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
		try (ExecutorService threads = Executors.newFixedThreadPool(BUYERS)) {
			List<Future<Attempt>> running = new ArrayList<>();
			for (Buyer buyer : buyers) {
				running.add(threads.submit(() -> {
					gate.await();
					Integer unit = attempt(saleId, buyer);
					long atMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start[0]);
					return new Attempt(buyer.number(), unit == null ? "SOLD_OUT" : "RESERVED", unit, atMs);
				}));
			}
			start[0] = System.nanoTime();
			gate.countDown();
			List<Attempt> attempts = new ArrayList<>();
			for (Future<Attempt> attempt : running) {
				attempts.add(attempt.get());
			}
			attempts.sort(Comparator.comparingLong(Attempt::atMs));
			return attempts;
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
		return jdbc.sql("SELECT result FROM races ORDER BY created_at DESC LIMIT 1").query(String.class).optional();
	}

	Optional<String> byId(UUID id) {
		return jdbc.sql("SELECT result FROM races WHERE id = :id").param("id", id).query(String.class).optional();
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
		for (String table : List.of("idempotency_keys", "orders")) {
			jdbc.sql("DELETE FROM " + table + " WHERE sale_id IN (:old)").param("old", old).update();
		}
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
