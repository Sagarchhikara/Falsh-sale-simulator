package com.flashsale.payment;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;
import com.flashsale.payment.PaymentGateway.Outcome;

@Service
class PaymentService {

	private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

	private record PayableOrder(long pricePaise, boolean payable) {
	}

	private record Refund(UUID id, String gatewayRef, long amountPaise) {
	}

	private record Settled(UUID id, UUID orderId) {
	}

	private final JdbcClient jdbc;
	private final PaymentGateway gateway;

	PaymentService(JdbcClient jdbc, PaymentGateway gateway) {
		this.jdbc = jdbc;
		this.gateway = gateway;
	}

	/** Not one transaction on purpose: the payment must be saved before the gateway hears about it. */
	void start(UUID userId, UUID orderId, Outcome outcome) {
		PayableOrder order = jdbc.sql("""
				SELECT price_paise, status = 'RESERVED' AND expires_at > now() AS payable
				FROM orders
				WHERE id = :orderId AND user_id = :userId
				""")
				.param("orderId", orderId)
				.param("userId", userId)
				.query(PayableOrder.class)
				.optional()
				.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "This order doesn't exist."));
		if (!order.payable()) {
			throw new ApiException(ErrorCode.ORDER_NOT_PAYABLE, "This order isn't held any more.");
		}
		String gatewayRef = UUID.randomUUID().toString();
		int created = jdbc.sql("""
				INSERT INTO payments (order_id, status, amount_paise, gateway_ref)
				VALUES (:orderId, 'PENDING', :amount, :gatewayRef)
				ON CONFLICT (order_id) WHERE status = 'PENDING' DO NOTHING
				""")
				.param("orderId", orderId)
				.param("amount", order.pricePaise())
				.param("gatewayRef", gatewayRef)
				.update();
		if (created == 0) {
			throw new ApiException(ErrorCode.PAYMENT_IN_PROGRESS, "A payment for this order is already running.");
		}
		gateway.charge(gatewayRef, order.pricePaise(), outcome);
	}

	/** Handles a callback whose signature was already checked. */
	@Transactional
	void settle(String gatewayRef, boolean succeeded) {
		Optional<Settled> payment = jdbc.sql("""
				UPDATE payments
				SET status = :status, updated_at = now()
				WHERE gateway_ref = :gatewayRef AND status = 'PENDING'
				RETURNING id, order_id
				""")
				.param("status", succeeded ? "SUCCEEDED" : "FAILED")
				.param("gatewayRef", gatewayRef)
				.query(Settled.class)
				.optional();
		if (payment.isEmpty()) {
			return; // a duplicate callback
		}
		UUID orderId = payment.get().orderId();
		if (!succeeded) {
			log.info("Payment for order {} is FAILED", orderId);
			return;
		}
		Optional<UUID> paidSale = jdbc.sql("""
				UPDATE orders
				SET status = 'PAID', paid_at = now()
				WHERE id = :orderId
				  AND status = 'RESERVED'
				  AND expires_at > now()
				RETURNING sale_id
				""")
				.param("orderId", orderId)
				.query(UUID.class)
				.optional();
		if (paidSale.isPresent()) {
			log.info("Order {} in sale {} is PAID", orderId, paidSale.get());
			return;
		}
		jdbc.sql("UPDATE payments SET status = 'REFUND_DUE' WHERE id = :id").param("id", payment.get().id()).update();
		log.info("Payment for order {} came too late and is REFUND_DUE", orderId);
	}

	/** If the app stops between the two steps, the refund is requested again. The gateway must allow that. */
	@Scheduled(fixedDelay = 10_000)
	void refundLatePayments() {
		List<Refund> due = jdbc.sql("""
				SELECT id, gateway_ref, amount_paise FROM payments WHERE status = 'REFUND_DUE' ORDER BY created_at
				""")
				.query(Refund.class)
				.list();
		for (Refund refund : due) {
			gateway.refund(refund.gatewayRef(), refund.amountPaise());
			jdbc.sql("UPDATE payments SET status = 'REFUNDED', updated_at = now() WHERE id = :id AND status = 'REFUND_DUE'")
					.param("id", refund.id())
					.update();
		}
	}
}
