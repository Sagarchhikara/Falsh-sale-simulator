package com.flashsale.race;

import java.util.List;
import java.util.UUID;

/** A finished race, exactly as the API returns it. */
record Race(UUID id, int buyers, int units, List<Side> sides) {

	record Side(String strategy, int orders, int oversoldBy, long durationMs, List<Attempt> attempts) {
	}

	/** unit is null when the buyer was told "sold out". atMs counts from the start of this side. */
	record Attempt(int buyer, String result, Integer unit, long atMs) {
	}
}
