package com.flashsale.reservation;

import java.util.OptionalInt;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/** Locks the sale row first, so buyers pass one at a time and nobody can read a number that is about to change. */
class RowLockStrategy implements ReservationStrategy {

	/**
	 * The lock must come before the inserts. Each insert takes a shared lock on the sale row through its foreign key.
	 * Two buyers holding that shared lock would then both wait for the other to let go: a deadlock.
	 */
	@Override
	public void beforeInserts(JdbcClient jdbc, UUID saleId) {
		jdbc.sql("SELECT id FROM sales WHERE id = :saleId FOR UPDATE")
				.param("saleId", saleId)
				.query(UUID.class)
				.single();
	}

	/** Reading and then writing is safe here, because the lock is held until the transaction ends. */
	@Override
	public OptionalInt takeUnit(JdbcClient jdbc, UUID saleId) {
		int stock = jdbc.sql("""
				SELECT CASE WHEN status = 'PUBLISHED' THEN available_stock ELSE 0 END
				FROM sales
				WHERE id = :saleId
				""")
				.param("saleId", saleId)
				.query(Integer.class)
				.single();
		if (stock == 0) {
			return OptionalInt.empty();
		}
		jdbc.sql("UPDATE sales SET available_stock = available_stock - 1 WHERE id = :saleId")
				.param("saleId", saleId)
				.update();
		return OptionalInt.of(stock);
	}
}
