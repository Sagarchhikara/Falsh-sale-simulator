package com.flashsale.catalog;

import java.time.Instant;
import java.util.UUID;

/** One row of the sales table, joined with its product. */
record Sale(UUID id, UUID productId, String productName, String productDescription, String productImageUrl,
		long pricePaise, int totalStock, int availableStock, Instant startsAt, Instant endsAt, int holdSeconds,
		SaleStatus status, Strategy strategy) {

	enum Phase {
		UPCOMING, OPEN, SOLD_OUT, PAUSED, ENDED
	}

	Phase phaseAt(Instant now) {
		if (status == SaleStatus.ENDED || !now.isBefore(endsAt)) {
			return Phase.ENDED;
		}
		if (status == SaleStatus.PAUSED) {
			return Phase.PAUSED;
		}
		if (now.isBefore(startsAt)) {
			return Phase.UPCOMING;
		}
		return availableStock == 0 ? Phase.SOLD_OUT : Phase.OPEN;
	}
}
