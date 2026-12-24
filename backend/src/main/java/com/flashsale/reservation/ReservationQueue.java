package com.flashsale.reservation;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessage;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;

import tools.jackson.databind.json.JsonMapper;

/**
 * QUEUE: accepts a request at once and answers it a little later. The buyer gets a ticket and asks for the result. The
 * worker takes requests in the order they came and reserves like ATOMIC. A request may be delivered twice; its
 * idempotency key makes the second delivery harmless.
 */
@Component
class ReservationQueue {

	private static final Logger log = LoggerFactory.getLogger(ReservationQueue.class);
	private static final String STREAM = "reservations";
	private static final String WORKERS = "workers";
	private static final int BATCH = 50;
	private static final Duration DEAD_AFTER = Duration.ofSeconds(10);
	private static final Duration KEEP_ANSWER = Duration.ofMinutes(10);

	/** What the buyer would have heard without a queue: a reservation or a refusal. */
	private record Answer(Reservation reservation, ErrorCode refusal, String detail, Map<String, Object> extra) {
	}

	private final OptionalRedis redis;
	private final ReservationService reservations;
	private final LiveMetrics metrics;
	private final JsonMapper json;
	private final Consumer worker = Consumer.from(WORKERS, UUID.randomUUID().toString());

	ReservationQueue(OptionalRedis redis, ReservationService reservations, LiveMetrics metrics, JsonMapper json) {
		this.redis = redis;
		this.reservations = reservations;
		this.metrics = metrics;
		this.json = json;
	}

	/** Returns the ticket, or nothing if Redis is down. */
	Optional<String> add(UUID saleId, UUID userId, UUID key) {
		return redis.ask(r -> r.opsForStream().add(STREAM,
				Map.of("sale", saleId.toString(), "user", userId.toString(), "key", key.toString())))
				.map(RecordId::getValue);
	}

	/** Empty while the request is still waiting. A refusal is thrown, just like without a queue. */
	Optional<Reservation> result(UUID userId, String ticket) {
		if (!ticket.matches("\\d{1,19}-\\d{1,19}")) {
			throw unknownTicket();
		}
		boolean waiting = redis.ask(r -> r.<String, String>opsForStream().range(STREAM, Range.just(ticket)))
				.orElse(List.of())
				.stream()
				.anyMatch(request -> userId.toString().equals(request.getValue().get("user")));
		if (waiting) {
			return Optional.empty();
		}
		// The answer is saved before the request leaves the stream, so it must be here by now.
		Answer answer = redis.ask(r -> r.opsForValue().get(answerName(userId, ticket)))
				.map(text -> json.readValue(text, Answer.class))
				.orElseThrow(ReservationQueue::unknownTicket);
		if (answer.refusal() != null) {
			throw new ApiException(answer.refusal(), answer.detail(), answer.extra());
		}
		return Optional.of(answer.reservation());
	}

	/** Asks Redis 50 times a second. One blocking read would do too, but it needs a connection of its own. */
	@Scheduled(fixedDelay = 20)
	void work() {
		List<MapRecord<String, String, String>> requests;
		do {
			requests = redis.ask(this::nextRequests).orElse(List.of());
			requests.forEach(this::handle);
		}
		while (!requests.isEmpty());
	}

	private List<MapRecord<String, String, String>> nextRequests(StringRedisTemplate r) {
		var stream = r.<String, String>opsForStream();
		try {
			return stream.read(worker, StreamReadOptions.empty().count(BATCH),
					StreamOffset.create(STREAM, ReadOffset.lastConsumed()));
		}
		catch (RedisSystemException e) {
			// The group of workers doesn't exist: this is the first start, or Redis lost its data.
			stream.createGroup(STREAM, ReadOffset.from("0"), WORKERS);
			return List.of();
		}
	}

	/** A worker that died leaves requests without an answer. After 10 seconds another worker takes them over. */
	@Scheduled(initialDelay = 5000, fixedDelay = 5000)
	void takeOver() {
		redis.ask(r -> {
			var stream = r.<String, String>opsForStream();
			RecordId[] unanswered = stream.pending(STREAM, WORKERS, Range.unbounded(), BATCH, DEAD_AFTER)
					.stream()
					.map(PendingMessage::getId)
					.toArray(RecordId[]::new);
			return unanswered.length == 0 ? null
					: stream.claim(STREAM, WORKERS, worker.getName(), DEAD_AFTER, unanswered);
		}).orElse(List.of()).forEach(this::handle);
	}

	private void handle(MapRecord<String, String, String> request) {
		Map<String, String> fields = request.getValue();
		UUID userId = UUID.fromString(fields.get("user"));
		Answer answer;
		try {
			answer = new Answer(metrics.measure(() -> reservations.reserve(UUID.fromString(fields.get("sale")), userId,
					UUID.fromString(fields.get("key")))), null, null, null);
		}
		catch (ApiException e) {
			answer = new Answer(null, e.code(), e.getMessage(), e.extra());
		}
		catch (RuntimeException e) {
			// Nothing was decided, for example because the database is down. takeOver() will try it again.
			log.error("Request {} failed and stays in the queue", request.getId(), e);
			return;
		}
		String text = json.writeValueAsString(answer);
		redis.ask(r -> {
			// In this order, a crash can repeat a request but never lose its answer.
			r.opsForValue().set(answerName(userId, request.getId().getValue()), text, KEEP_ANSWER);
			r.opsForStream().acknowledge(STREAM, WORKERS, request.getId());
			return r.opsForStream().delete(STREAM, request.getId());
		});
	}

	/** The buyer's ID is part of the name, so a ticket is useless to anyone else. */
	private static String answerName(UUID userId, String ticket) {
		return "answer:" + userId + ":" + ticket;
	}

	private static ApiException unknownTicket() {
		return new ApiException(ErrorCode.NOT_FOUND, "This ticket isn't known any more. Send the request again.");
	}
}
