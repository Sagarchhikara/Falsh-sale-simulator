package com.flashsale.reservation;

import java.util.OptionalInt;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Checks and reduces the stock in one statement. If another buyer is changing the row, PostgreSQL waits for them and
 * then checks the condition again on the new value, so the check can never be out of date.
 */
class AtomicStrategy implements ReservationStrategy {

	@Override
	public OptionalInt takeUnit(JdbcClient jdbc, UUID saleId) {
		return jdbc.sql("""
				UPDATE sales
				SET available_stock = available_stock - 1
				WHERE id = :saleId
				  AND status = 'PUBLISHED'
				  AND available_stock > 0
				RETURNING available_stock + 1 AS unit_number
				""")
				.param("saleId", saleId)
				.query(Integer.class)
				.optional()
				.map(OptionalInt::of)
				.orElse(OptionalInt.empty());
	}
}
