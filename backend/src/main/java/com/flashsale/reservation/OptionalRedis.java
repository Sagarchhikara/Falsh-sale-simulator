package com.flashsale.reservation;

import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Runs Redis commands, and lets the caller go on without Redis when it is down. After a failure, one caller per second
 * tries again and the others get their answer at once, so a slow Redis can't hold up the whole shop.
 */
@Component
class OptionalRedis {

	private static final Logger log = LoggerFactory.getLogger(OptionalRedis.class);
	private static final long PAUSE = TimeUnit.SECONDS.toNanos(1);

	private final StringRedisTemplate redis;
	private final AtomicLong nextTry = new AtomicLong(System.nanoTime());
	private volatile boolean up;

	OptionalRedis(StringRedisTemplate redis) {
		this.redis = redis;
	}

	/** Empty if Redis is down or has no such value. */
	<T> Optional<T> ask(Function<StringRedisTemplate, T> command) {
		long now = System.nanoTime();
		long next = nextTry.get();
		if (!up && (now - next < 0 || !nextTry.compareAndSet(next, now + PAUSE))) {
			return Optional.empty();
		}
		try {
			T answer = command.apply(redis);
			if (!up) {
				up = true;
				log.info("Redis is available");
			}
			return Optional.ofNullable(answer);
		}
		catch (DataAccessException e) {
			if (up) {
				up = false;
				log.warn("Redis is down, going on without it: {}", e.getMessage());
			}
			nextTry.set(System.nanoTime() + PAUSE);
			return Optional.empty();
		}
	}
}
