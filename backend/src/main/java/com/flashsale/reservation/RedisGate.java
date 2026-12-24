package com.flashsale.reservation;

import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import com.flashsale.order.HoldEnded;
import com.flashsale.reservation.ReservationService.SaleRules;

/**
 * REDIS: turns most sold-out buyers away before they reach the database. For each sale, Redis lists the buyers who have
 * a unit or are getting one. That list can be wrong for a while, but PostgreSQL still decides who gets a unit, so a
 * mistake here can never oversell.
 */
@Component
class RedisGate {

	private static final Duration KEEP_LIST = Duration.ofDays(1);

	/**
	 * The stock left is the total stock minus the buyers listed, so listing a buyer is what takes a unit. Redis runs a
	 * script as one step, so two buyers can't both take the last place.
	 */
	private static final RedisScript<String> ENTER = RedisScript.of("""
			if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 1 then
			  return 'LISTED'
			end
			if redis.call('HLEN', KEYS[1]) >= tonumber(ARGV[3]) then
			  return 'FULL'
			end
			redis.call('HSET', KEYS[1], ARGV[1], ARGV[2])
			redis.call('EXPIRE', KEYS[1], ARGV[4])
			return 'ENTERED'
			""", String.class);

	/** Does nothing if the buyer is listed with a newer request. */
	private static final RedisScript<Long> LEAVE = RedisScript.of("""
			if redis.call('HGET', KEYS[1], ARGV[1]) == ARGV[2] then
			  return redis.call('HDEL', KEYS[1], ARGV[1])
			end
			return 0
			""", Long.class);

	private record Difference(UUID saleId, String userId, String key, boolean onlyInRedis) {
	}

	private final OptionalRedis redis;
	private final ReservationService reservations;
	private final JdbcClient jdbc;
	private Set<Difference> lastDifferences = Set.of();

	RedisGate(OptionalRedis redis, ReservationService reservations, JdbcClient jdbc) {
		this.redis = redis;
		this.reservations = reservations;
		this.jdbc = jdbc;
	}

	Reservation reserve(UUID saleId, SaleRules sale, UUID userId, UUID key) {
		String answer = enter(saleId, sale, userId, key);
		if (answer.equals("FULL")) {
			throw ReservationService.soldOut();
		}
		boolean hasUnit = false;
		try {
			// A buyer who is already listed also gets here: the database knows if this is a repeat or a second order.
			Reservation result = reservations.reserve(saleId, userId, key);
			hasUnit = result.isActive();
			if (answer.equals("LISTED") && result.isNew()) {
				list(saleId, userId.toString(), key.toString()); // the listed hold has just ended, this one replaces it
			}
			return result;
		}
		finally {
			if (answer.equals("ENTERED") && !hasUnit) {
				leave(saleId, userId.toString(), key.toString());
			}
		}
	}

	private String enter(UUID saleId, SaleRules sale, UUID userId, UUID key) {
		if (Instant.now().isBefore(sale.startsAt())) {
			return "TOO_EARLY"; // the database refuses it; taking a place would make others hear "sold out"
		}
		return redis.ask(r -> r.execute(ENTER, List.of(name(saleId)), userId.toString(), key.toString(),
				String.valueOf(sale.totalStock()), String.valueOf(KEEP_LIST.toSeconds()))).orElse("REDIS_DOWN");
	}

	/** Spring calls this after the transaction that ended the hold has committed. */
	@TransactionalEventListener
	void release(HoldEnded hold) {
		leave(hold.saleId(), hold.userId().toString(), hold.key().toString());
	}

	/**
	 * Repairs what a crash or a stopped Redis left behind. A request that is being handled right now also looks like a
	 * difference, so only one that is still there at the next check is corrected.
	 */
	@Scheduled(fixedDelay = 10_000)
	void compareWithDatabase() {
		Set<Difference> differences = new HashSet<>();
		for (UUID saleId : openSales()) {
			Optional<Map<String, String>> listed = redis.ask(r -> r.<String, String>opsForHash().entries(name(saleId)));
			if (listed.isEmpty()) {
				return; // Redis is down, so there is nothing to repair yet
			}
			Map<String, String> holders = holders(saleId);
			addMissing(differences, saleId, listed.get(), holders, true);
			addMissing(differences, saleId, holders, listed.get(), false);
		}
		for (Difference difference : differences) {
			if (!lastDifferences.contains(difference)) {
				continue;
			}
			if (difference.onlyInRedis()) {
				leave(difference.saleId(), difference.userId(), difference.key());
			}
			else {
				list(difference.saleId(), difference.userId(), difference.key());
			}
		}
		lastDifferences = differences;
	}

	private static void addMissing(Set<Difference> differences, UUID saleId, Map<String, String> these,
			Map<String, String> others, boolean onlyInRedis) {
		these.forEach((userId, key) -> {
			if (!key.equals(others.get(userId))) {
				differences.add(new Difference(saleId, userId, key, onlyInRedis));
			}
		});
	}

	private List<UUID> openSales() {
		return jdbc.sql("""
				SELECT id FROM sales
				WHERE strategy = 'REDIS' AND status IN ('PUBLISHED', 'PAUSED') AND now() < ends_at
				""")
				.query(UUID.class)
				.list();
	}

	/** Each buyer with a held or paid order, and the request that made it. */
	private Map<String, String> holders(UUID saleId) {
		record Holder(String userId, String key) {
		}
		return jdbc.sql("""
				SELECT o.user_id, k.key
				FROM orders o
				JOIN idempotency_keys k ON k.user_id = o.user_id AND k.order_id = o.id
				WHERE o.sale_id = :saleId AND o.status IN ('RESERVED', 'PAID')
				""")
				.param("saleId", saleId)
				.query(Holder.class)
				.list()
				.stream()
				.collect(Collectors.toMap(Holder::userId, Holder::key));
	}

	private void list(UUID saleId, String userId, String key) {
		redis.ask(r -> {
			r.opsForHash().put(name(saleId), userId, key);
			return r.expire(name(saleId), KEEP_LIST);
		});
	}

	private void leave(UUID saleId, String userId, String key) {
		redis.ask(r -> r.execute(LEAVE, List.of(name(saleId)), userId, key));
	}

	private static String name(UUID saleId) {
		return "gate:" + saleId;
	}
}
