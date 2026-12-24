package com.flashsale.order;

import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;

/**
 * Reads orders and ends holds. Anything that returns a unit locks the sale row first and the order row second, the
 * same way round as RowLockStrategy. Taking them in opposite orders could deadlock.
 */
@Service
class OrderService {

	private static final Logger log = LoggerFactory.getLogger(OrderService.class);
	private static final int EXPIRY_BATCH = 100;

	private static final String SELECT_ORDER = """
			SELECT o.id, o.sale_id, p.name AS product_name, p.image_url AS product_image_url, o.status, o.price_paise,
			       o.expires_at, o.paid_at, o.created_at,
			       (SELECT status FROM payments WHERE order_id = o.id ORDER BY created_at DESC LIMIT 1) AS payment_status
			FROM orders o
			JOIN sales s ON s.id = o.sale_id
			JOIN products p ON p.id = s.product_id
			""";

	private final JdbcClient jdbc;
	private final ApplicationEventPublisher events;

	OrderService(JdbcClient jdbc, ApplicationEventPublisher events) {
		this.jdbc = jdbc;
		this.events = events;
	}

	List<Order> list(UUID userId, UUID saleId, int offset, int limit) {
		return jdbc.sql(SELECT_ORDER + """
				WHERE o.user_id = :userId AND (CAST(:saleId AS uuid) IS NULL OR o.sale_id = :saleId)
				ORDER BY o.created_at DESC, o.id
				OFFSET :offset LIMIT :limit
				""")
				.param("userId", userId)
				.param("saleId", saleId)
				.param("offset", offset)
				.param("limit", limit)
				.query(Order.class)
				.list();
	}

	/** Someone else's order looks exactly like one that doesn't exist. */
	Order one(UUID userId, UUID orderId) {
		return jdbc.sql(SELECT_ORDER + "WHERE o.id = :orderId AND o.user_id = :userId")
				.param("orderId", orderId)
				.param("userId", userId)
				.query(Order.class)
				.optional()
				.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "This order doesn't exist."));
	}

	@Transactional
	Order cancel(UUID userId, UUID orderId) {
		UUID saleId = one(userId, orderId).saleId();
		lockSale(saleId);
		int cancelled = jdbc.sql("""
				UPDATE orders o
				SET status = 'CANCELLED'
				FROM sales s
				WHERE o.id = :orderId AND o.user_id = :userId AND o.status = 'RESERVED'
				  AND s.id = o.sale_id AND s.strategy <> 'NAIVE'
				""")
				.param("orderId", orderId)
				.param("userId", userId)
				.update();
		if (cancelled == 0) {
			throw new ApiException(ErrorCode.ORDER_NOT_CANCELLABLE, "Only a held order can be cancelled.");
		}
		returnUnits(saleId, 1);
		tellRedis(List.of(orderId));
		log.info("Order {} in sale {} is CANCELLED", orderId, saleId);
		return one(userId, orderId);
	}

	List<UUID> salesWithOverdueHolds() {
		return jdbc.sql("""
				SELECT DISTINCT o.sale_id
				FROM orders o
				JOIN sales s ON s.id = o.sale_id
				WHERE o.status = 'RESERVED'
				  AND o.expires_at <= now()
				  AND s.strategy <> 'NAIVE' AND s.purpose <> 'RACE'
				""")
				.query(UUID.class)
				.list();
	}

	/**
	 * Expires up to 100 overdue holds of one sale and returns their units. SKIP LOCKED passes over orders that a
	 * payment is changing at this moment; if that payment comes too late, the next run finds them.
	 *
	 * @return true if there may be more
	 */
	@Transactional
	boolean expireBatch(UUID saleId) {
		lockSale(saleId);
		List<UUID> expired = jdbc.sql("""
				WITH due AS (
				  SELECT id
				  FROM orders
				  WHERE sale_id = :saleId
				    AND status = 'RESERVED'
				    AND expires_at <= now()
				  ORDER BY expires_at
				  LIMIT :batch
				  FOR UPDATE SKIP LOCKED
				)
				UPDATE orders
				SET status = 'EXPIRED'
				WHERE id IN (SELECT id FROM due)
				RETURNING id
				""")
				.param("saleId", saleId)
				.param("batch", EXPIRY_BATCH)
				.query(UUID.class)
				.list();
		if (!expired.isEmpty()) {
			returnUnits(saleId, expired.size());
			tellRedis(expired);
			expired.forEach(orderId -> log.info("Order {} in sale {} is EXPIRED", orderId, saleId));
		}
		return expired.size() == EXPIRY_BATCH;
	}

	/** NO KEY UPDATE still allows other buyers to insert orders for this sale while the lock is held. */
	private void lockSale(UUID saleId) {
		jdbc.sql("SELECT id FROM sales WHERE id = :saleId FOR NO KEY UPDATE")
				.param("saleId", saleId)
				.query(UUID.class)
				.single();
	}

	private void returnUnits(UUID saleId, int units) {
		jdbc.sql("UPDATE sales SET available_stock = available_stock + :units WHERE id = :saleId")
				.param("units", units)
				.param("saleId", saleId)
				.update();
	}

	/** Spring delivers these events only after this transaction commits, so no network call happens inside it. */
	private void tellRedis(List<UUID> endedOrders) {
		jdbc.sql("""
				SELECT o.sale_id, o.user_id, k.key
				FROM orders o
				JOIN sales s ON s.id = o.sale_id AND s.strategy = 'REDIS'
				JOIN idempotency_keys k ON k.user_id = o.user_id AND k.order_id = o.id
				WHERE o.id IN (:orderIds)
				""")
				.param("orderIds", endedOrders)
				.query(HoldEnded.class)
				.list()
				.forEach(events::publishEvent);
	}
}
