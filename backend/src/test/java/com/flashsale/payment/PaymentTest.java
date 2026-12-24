package com.flashsale.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;

import com.flashsale.EveryFixedStrategy;
import com.flashsale.IntegrationTest;

class PaymentTest extends IntegrationTest {

	private UUID sale;
	private String buyer;
	private UUID order;

	@BeforeEach
	void holdAUnit() {
		sale = openSale("ATOMIC", 5);
		buyer = newBuyerToken();
		order = hold(sale, buyer);
	}

	@Test
	void aSuccessfulPaymentPaysTheOrder() {
		assertThat(pay("SUCCESS").status()).isEqualTo(202);

		awaitOrder("PAID", "SUCCEEDED");
		assertThat(availableStock(sale)).isEqualTo(4);
		assertThat(pay("SUCCESS").text("code")).isEqualTo("ORDER_NOT_PAYABLE");
	}

	@Test
	void aFailedPaymentKeepsTheHoldAndMayBeTriedAgain() {
		pay("FAIL");
		awaitOrder("RESERVED", "FAILED");

		pay("SUCCESS");
		awaitOrder("PAID", "SUCCEEDED");
	}

	@Test
	void onlyOnePaymentRunsAtATimeAndSlowOnesStillArrive() {
		assertThat(pay("SLOW_SUCCESS").status()).isEqualTo(202);

		assertThat(pay("SUCCESS").text("code")).isEqualTo("PAYMENT_IN_PROGRESS");
		await().atMost(Duration.ofSeconds(15)).until(() -> status(order).equals("PAID"));
	}

	@Test
	void aDuplicateCallbackChangesNothingTheSecondTime() throws Exception {
		String reference = pendingPayment(order);
		assertThat(callback(reference, "SUCCEEDED").status()).isEqualTo(200);
		Map<String, Object> before = row();

		assertThat(callback(reference, "SUCCEEDED").status()).isEqualTo(200);
		assertThat(callback(reference, "FAILED").status()).isEqualTo(200);

		assertThat(row()).isEqualTo(before).containsEntry("order_status", "PAID").containsEntry("status", "SUCCEEDED");
	}

	@Test
	void theDuplicateOutcomePaysOnce() throws Exception {
		pay("DUPLICATE");
		awaitOrder("PAID", "SUCCEEDED");
		Thread.sleep(1500);
		assertThat(row()).containsEntry("order_status", "PAID").containsEntry("status", "SUCCEEDED");
	}

	@Test
	void aWrongOrOldSignatureIsRejected() throws Exception {
		String reference = pendingPayment(order);
		String body = body(reference, "SUCCEEDED");
		String now = String.valueOf(Instant.now().getEpochSecond());
		String old = String.valueOf(Instant.now().minusSeconds(301).getEpochSecond());

		for (Reply reply : List.of(send(body, now, "00"), send(body, old, sign(old, body)),
				send(body.replace("SUCCEEDED", "FAILED"), now, sign(now, body)), send(body, "soon", sign("soon", body)),
				post("/api/webhooks/payments", null, body))) {
			assertThat(reply.status()).isEqualTo(401);
			assertThat(reply.text("code")).isEqualTo("BAD_SIGNATURE");
		}
		assertThat(row()).containsEntry("status", "PENDING");
	}

	@Test
	void aSuccessAfterTheHoldEndedIsRefundedAndTheOrderStaysExpired() throws Exception {
		String reference = pendingPayment(order);
		jdbc.sql("UPDATE orders SET expires_at = now() WHERE id = :id").param("id", order).update();

		// Whether or not the expiry job has run yet, the payment is already too late.
		assertThat(callback(reference, "SUCCEEDED").status()).isEqualTo(200);

		assertThat(row().get("status")).isIn("REFUND_DUE", "REFUNDED");
		await().atMost(Duration.ofSeconds(15)).until(() -> row().get("status").equals("REFUNDED"));
		assertThat(status(order)).isEqualTo("EXPIRED");
		assertThat(availableStock(sale)).isEqualTo(5);
	}

	@Test
	void anExpiredHoldOrSomeoneElsesOrderCannotBePaid() {
		assertThat(post("/api/orders/" + order + "/payments", newBuyerToken(), Map.of("outcome", "SUCCESS")).status())
				.isEqualTo(404);
		assertThat(pay("MAGIC").status()).isEqualTo(400);

		jdbc.sql("UPDATE orders SET expires_at = now() WHERE id = :id").param("id", order).update();
		assertThat(pay("SUCCESS").text("code")).isEqualTo("ORDER_NOT_PAYABLE");
	}

	/** 100 orders whose payment arrives while the expiry job is working on them. */
	@EveryFixedStrategy
	void whenPaymentAndExpiryMeetExactlyOneWins(String strategy) throws Exception {
		UUID bigSale = openSale(strategy, 100);
		List<UUID> orders = new ArrayList<>();
		List<String> references = new ArrayList<>();
		for (int i = 0; i < 100; i++) {
			orders.add(hold(bigSale, newBuyerToken()));
			references.add(pendingPayment(orders.get(i)));
		}
		jdbc.sql("UPDATE orders SET expires_at = clock_timestamp() + interval '1 second' WHERE sale_id = :sale")
				.param("sale", bigSale).update();

		together(100, i -> {
			sleep(400 + i * 12); // from 0.6 s before the holds end until 0.6 s after
			return callback(references.get(i), "SUCCEEDED");
		});

		await().atMost(Duration.ofSeconds(5)).until(() -> orders.stream().noneMatch(id -> status(id).equals("RESERVED")));
		List<String> outcomes = jdbc.sql("""
				SELECT DISTINCT o.status || '+' || replace(p.status, 'REFUND_DUE', 'REFUNDED')
				FROM orders o JOIN payments p ON p.order_id = o.id WHERE o.sale_id = :sale
				""").param("sale", bigSale).query(String.class).list();
		assertThat(outcomes).containsExactlyInAnyOrder("PAID+SUCCEEDED", "EXPIRED+REFUNDED");
		assertThat(stockDifference(bigSale)).isZero();
	}

	private Reply pay(String outcome) {
		return post("/api/orders/" + order + "/payments", buyer, Map.of("outcome", outcome));
	}

	/** A payment that the fake gateway knows nothing about, so the test decides when the callback comes. */
	private String pendingPayment(UUID orderId) {
		String reference = UUID.randomUUID().toString();
		jdbc.sql("""
				INSERT INTO payments (order_id, status, amount_paise, gateway_ref)
				VALUES (:order, 'PENDING', 249900, :reference)
				""").param("order", orderId).param("reference", reference).update();
		return reference;
	}

	private Reply callback(String reference, String status) {
		String timestamp = String.valueOf(Instant.now().getEpochSecond());
		String body = body(reference, status);
		return send(body, timestamp, sign(timestamp, body));
	}

	private Reply send(String body, String timestamp, String signature) {
		return call(HttpMethod.POST, "/api/webhooks/payments", null, body,
				Map.of("X-Timestamp", timestamp, "X-Signature", signature));
	}

	private static String body(String reference, String status) {
		return "{\"gatewayRef\":\"" + reference + "\",\"status\":\"" + status + "\"}";
	}

	private static String sign(String timestamp, String body) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(PAYMENT_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
			return HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
		}
		catch (java.security.GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	private Map<String, Object> row() {
		return jdbc.sql("""
				SELECT o.status AS order_status, o.paid_at, p.status, p.updated_at
				FROM payments p JOIN orders o ON o.id = p.order_id WHERE o.id = :id
				""").param("id", order).query().singleRow();
	}

	private String status(UUID orderId) {
		return jdbc.sql("SELECT status FROM orders WHERE id = :id").param("id", orderId).query(String.class).single();
	}

	private void awaitOrder(String orderStatus, String paymentStatus) {
		await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
			Reply reply = get("/api/orders/" + order, buyer);
			assertThat(reply.text("status")).isEqualTo(orderStatus);
			assertThat(reply.body().path("payment").path("status").asString()).isEqualTo(paymentStatus);
		});
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException e) {
			throw new IllegalStateException(e);
		}
	}
}
