package com.flashsale.order;

import java.time.Instant;
import java.util.UUID;

/** An order with the product it is for. */
record Order(UUID id, UUID saleId, String productName, String productImageUrl, String status, long pricePaise,
		Instant expiresAt, Instant paidAt, Instant createdAt, String paymentStatus) {
}
