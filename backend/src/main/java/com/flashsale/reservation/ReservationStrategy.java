package com.flashsale.reservation;

import java.util.OptionalInt;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;

/** One way of taking a unit from a sale. Both methods run inside the reservation's transaction. */
interface ReservationStrategy {

	/** Runs before anything is inserted. Only ROW_LOCK needs it. */
	default void beforeInserts(JdbcClient jdbc, UUID saleId) {
	}

	/** Takes one unit and returns its number, which is the stock seen just before taking it. Empty if none was taken. */
	OptionalInt takeUnit(JdbcClient jdbc, UUID saleId);
}
