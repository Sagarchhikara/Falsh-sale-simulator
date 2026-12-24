package com.flashsale.order;

import java.util.UUID;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Separate from OrderService because Spring starts a transaction only when another object calls the method. */
@Component
class ExpiryJob {

	private final OrderService orders;

	ExpiryJob(OrderService orders) {
		this.orders = orders;
	}

	@Scheduled(fixedDelay = 1000)
	void expireOverdueHolds() {
		for (UUID saleId : orders.salesWithOverdueHolds()) {
			boolean more = true;
			while (more) {
				more = orders.expireBatch(saleId);
			}
		}
	}
}
