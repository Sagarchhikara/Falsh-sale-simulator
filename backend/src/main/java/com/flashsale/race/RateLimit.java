package com.flashsale.race;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;

/** At most 5 races a minute per address. */
// shortcut: counts live in this process, move them to the database if the backend ever runs on several servers
class RateLimit {

	private static final int LIMIT = 5;
	private static final Duration WINDOW = Duration.ofMinutes(1);

	private final Map<String, Deque<Instant>> starts = new HashMap<>();

	synchronized void check(String address) {
		Instant windowStart = Instant.now().minus(WINDOW);
		starts.values().forEach(times -> times.removeIf(time -> time.isBefore(windowStart)));
		starts.values().removeIf(Deque::isEmpty);
		Deque<Instant> recent = starts.get(address);
		if (recent != null && recent.size() >= LIMIT) {
			long wait = Duration.between(windowStart, recent.getFirst()).toSeconds() + 1;
			throw new ApiException(ErrorCode.RATE_LIMITED, "Please wait " + wait + " seconds before the next race.",
					Map.of("retryAfterSeconds", wait));
		}
	}

	synchronized void count(String address) {
		starts.computeIfAbsent(address, key -> new ArrayDeque<>()).addLast(Instant.now());
	}

	synchronized void reset() {
		starts.clear();
	}
}
