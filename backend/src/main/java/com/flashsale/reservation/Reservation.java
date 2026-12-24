package com.flashsale.reservation;

import java.time.Instant;
import java.util.UUID;

/** The order a request ended up with. unitNumber is null when the request repeated an earlier one. */
public record Reservation(UUID orderId, String status, long pricePaise, Instant expiresAt, Integer unitNumber) {

	boolean isNew() {
		return unitNumber != null;
	}

	boolean isActive() {
		return status.equals("RESERVED") || status.equals("PAID");
	}
}
