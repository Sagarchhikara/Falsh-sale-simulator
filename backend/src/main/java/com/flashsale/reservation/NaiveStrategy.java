package com.flashsale.reservation;

import java.util.OptionalInt;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Broken on purpose. Between the read and the write, other buyers read the same number. All of them pass the check
 * and write the same new value, so many orders use up a single unit.
 */
class NaiveStrategy implements ReservationStrategy {

	@Override
	public OptionalInt takeUnit(JdbcClient jdbc, UUID saleId) {
		int stock = jdbc.sql("SELECT available_stock FROM sales WHERE id = :saleId")
				.param("saleId", saleId)
				.query(Integer.class)
				.single();
		if (stock == 0) {
			return OptionalInt.empty();
		}
		jdbc.sql("UPDATE sales SET available_stock = :newStock WHERE id = :saleId")
				.param("newStock", stock - 1)
				.param("saleId", saleId)
				.update();
		return OptionalInt.of(stock);
	}
}
