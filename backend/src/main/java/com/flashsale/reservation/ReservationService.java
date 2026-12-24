package com.flashsale.reservation;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.flashsale.catalog.Strategy;
import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;

/**
 * Holds one unit for a buyer. The numbered steps are the ones in the spec. It isn't tied to one connection pool, so
 * the shop and the race demo run exactly the same code on separate pools.
 */
public class ReservationService {

	private static final Map<Strategy, ReservationStrategy> STRATEGIES = Map.of(
			Strategy.NAIVE, new NaiveStrategy(),
			Strategy.ROW_LOCK, new RowLockStrategy(),
			Strategy.ATOMIC, new AtomicStrategy(),
			Strategy.REDIS, new AtomicStrategy(),
			Strategy.QUEUE, new AtomicStrategy());

	private record SaleState(Strategy strategy, String purpose, String status, long pricePaise, int availableStock,
			boolean open) {
	}

	/** What can't change after publishing, so it needs to be read from the database only once. */
	record SaleRules(Strategy strategy, int totalStock, Instant startsAt) {
	}

	private final JdbcClient jdbc;
	private final TransactionTemplate transaction;
	private final Set<String> purposes;
	private final Map<UUID, SaleRules> rules = new ConcurrentHashMap<>();

	/** Sales with any other purpose are treated as if they didn't exist. */
	public ReservationService(DataSource pool, Set<String> purposes) {
		this.jdbc = JdbcClient.create(pool);
		this.transaction = new TransactionTemplate(new JdbcTransactionManager(pool));
		this.purposes = purposes;
	}

	SaleRules rules(UUID saleId) {
		return rules.computeIfAbsent(saleId, this::readRules);
	}

	private SaleRules readRules(UUID saleId) {
		return jdbc.sql("""
				SELECT strategy, total_stock, starts_at
				FROM sales
				WHERE id = :saleId AND status <> 'DRAFT' AND purpose IN (:purposes)
				""")
				.param("saleId", saleId)
				.param("purposes", purposes)
				.query(SaleRules.class)
				.optional()
				.orElseThrow(ReservationService::unknownSale);
	}

	/** Any exception rolls back everything, so the stock change and the order are saved together or not at all. */
	public Reservation reserve(UUID saleId, UUID userId, UUID key) {
		return transaction.execute(status -> reserveInTransaction(saleId, userId, key));
	}

	private Reservation reserveInTransaction(UUID saleId, UUID userId, UUID key) {
		// 1. A repeat of a request that already succeeded gets its original order.
		Optional<Reservation> earlier = findByKey(saleId, userId, key);
		if (earlier.isPresent()) {
			return earlier.get();
		}

		// 2. Refuse early if there is nothing to buy, unless this request's twin has just bought the last unit.
		SaleState sale = readSale(saleId);
		if (!sale.open() || sale.availableStock() == 0) {
			return findByKey(saleId, userId, key).orElseThrow(() -> refusal(sale));
		}
		ReservationStrategy strategy = STRATEGIES.get(sale.strategy());
		strategy.beforeInserts(jdbc, saleId);

		// 3. Claim the key. If a twin is claiming it right now, PostgreSQL makes this insert wait for the result.
		UUID orderId = UUID.randomUUID();
		int claimed = jdbc.sql("""
				INSERT INTO idempotency_keys (user_id, key, sale_id, order_id)
				VALUES (:userId, :key, :saleId, :orderId)
				ON CONFLICT DO NOTHING
				""")
				.param("userId", userId)
				.param("key", key)
				.param("saleId", saleId)
				.param("orderId", orderId)
				.update();
		if (claimed == 0) {
			return findByKey(saleId, userId, key).orElseThrow();
		}

		// 4. The one_active_order index allows a single held or paid order per buyer.
		int inserted = jdbc.sql("""
				INSERT INTO orders (id, sale_id, user_id, status, price_paise, expires_at)
				SELECT :orderId, id, :userId, 'RESERVED', :pricePaise, now() + hold_seconds * interval '1 second'
				FROM sales
				WHERE id = :saleId
				ON CONFLICT (sale_id, user_id) WHERE status IN ('RESERVED', 'PAID') DO NOTHING
				""")
				.param("orderId", orderId)
				.param("userId", userId)
				.param("pricePaise", sale.pricePaise())
				.param("saleId", saleId)
				.update();
		if (inserted == 0) {
			throw alreadyOrdered(saleId, userId);
		}

		// 5. Take the unit.
		OptionalInt unit = strategy.takeUnit(jdbc, saleId);
		if (unit.isEmpty()) {
			throw refusal(readSale(saleId));
		}
		return findOrder(orderId, unit.getAsInt());
	}

	private SaleState readSale(UUID saleId) {
		return jdbc.sql("""
				SELECT s.strategy, s.purpose, s.status, p.price_paise, s.available_stock,
				       s.status = 'PUBLISHED' AND now() >= s.starts_at AND now() < s.ends_at AS open
				FROM sales s
				JOIN products p ON p.id = s.product_id
				WHERE s.id = :saleId
				""")
				.param("saleId", saleId)
				.query(SaleState.class)
				.optional()
				.filter(sale -> purposes.contains(sale.purpose()) && !sale.status().equals("DRAFT"))
				.orElseThrow(ReservationService::unknownSale);
	}

	private Optional<Reservation> findByKey(UUID saleId, UUID userId, UUID key) {
		record KeyRow(UUID saleId, UUID orderId) {
		}
		Optional<KeyRow> row = jdbc.sql("""
				SELECT sale_id, order_id FROM idempotency_keys WHERE user_id = :userId AND key = :key
				""")
				.param("userId", userId)
				.param("key", key)
				.query(KeyRow.class)
				.optional();
		if (row.isPresent() && !row.get().saleId().equals(saleId)) {
			throw new ApiException(ErrorCode.IDEMPOTENCY_KEY_REUSED, "This request ID was used for another sale.");
		}
		return row.map(found -> findOrder(found.orderId(), null));
	}

	private Reservation findOrder(UUID orderId, Integer unitNumber) {
		return jdbc.sql("""
				SELECT id AS order_id, status, price_paise, expires_at, CAST(:unitNumber AS integer) AS unit_number
				FROM orders
				WHERE id = :orderId
				""")
				.param("orderId", orderId)
				.param("unitNumber", unitNumber)
				.query(Reservation.class)
				.single();
	}

	private ApiException alreadyOrdered(UUID saleId, UUID userId) {
		// Empty only if that order ended a moment ago; then the buyer can simply press Buy again.
		Map<String, Object> existing = jdbc.sql("""
				SELECT id FROM orders
				WHERE sale_id = :saleId AND user_id = :userId AND status IN ('RESERVED', 'PAID')
				""")
				.param("saleId", saleId)
				.param("userId", userId)
				.query(UUID.class)
				.optional()
				.<Map<String, Object>>map(id -> Map.of("orderId", id))
				.orElse(Map.of());
		return new ApiException(ErrorCode.ALREADY_ORDERED, "You already have a unit in this sale.", existing);
	}

	private static ApiException refusal(SaleState sale) {
		return sale.open() ? soldOut()
				: new ApiException(ErrorCode.SALE_NOT_OPEN, "This sale isn't open right now.");
	}

	static ApiException soldOut() {
		return new ApiException(ErrorCode.SOLD_OUT, "No units are left in this sale.");
	}

	private static ApiException unknownSale() {
		return new ApiException(ErrorCode.NOT_FOUND, "This sale doesn't exist.");
	}
}
