package com.flashsale.reservation;

import java.time.Duration;
import java.util.ArrayList;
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
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;
import com.flashsale.reservation.ReservationService.Request;
import com.flashsale.reservation.ReservationService.Result;

import tools.jackson.databind.json.JsonMapper;

/**
 * QUEUE: accepts a request at once and answers it a little later. The buyer gets a ticket and asks for the result. The
 * worker takes requests in the order they came and saves up to one batch of them in a single transaction. A request may
 * be delivered twice; its idempotency key makes the second delivery harmless.
 */
@Component
class ReservationQueue {

	private static final Logger log = LoggerFactory.getLogger(ReservationQueue.class);
	private static final String STREAM = "reservations";
	private static final String WORKERS = "workers";
	private static final int BATCH = 50;
	private static final Duration DEAD_AFTER = Duration.ofSeconds(10);
	private static final Duration KEEP_ANSWER = Duration.ofMinutes(10);

	/** Saves each answer and takes its request out of the queue, all in one step. */
	private static final RedisScript<Void> SAVE_ANSWERS = RedisScript.of("""
			for i = 2, #KEYS do
			  redis.call('SET', KEYS[i], ARGV[2 * i], 'EX', ARGV[2])
			  redis.call('XACK', KEYS[1], ARGV[1], ARGV[2 * i - 1])
			  redis.call('XDEL', KEYS[1], ARGV[2 * i - 1])
			end
			""", Void.class);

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
			handle(requests);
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
		handle(redis.ask(r -> {
			var stream = r.<String, String>opsForStream();
			RecordId[] unanswered = stream.pending(STREAM, WORKERS, Range.unbounded(), BATCH, DEAD_AFTER)
					.stream()
					.map(PendingMessage::getId)
					.toArray(RecordId[]::new);
			return unanswered.length == 0 ? null
					: stream.claim(STREAM, WORKERS, worker.getName(), DEAD_AFTER, unanswered);
		}).orElse(List.of()));
	}

	/**
	 * Requests for one sale that come one after another share a transaction. The order across sales stays as it came,
	 * because the first request with an idempotency key must be the one that claims it.
	 */
	private void handle(List<MapRecord<String, String, String>> requests) {
		int first = 0;
		for (int i = 1; i <= requests.size(); i++) {
			if (i == requests.size() || !saleOf(requests.get(i)).equals(saleOf(requests.get(first)))) {
				handleSale(saleOf(requests.get(first)), requests.subList(first, i));
				first = i;
			}
		}
	}

	private static UUID saleOf(MapRecord<String, String, String> message) {
		return UUID.fromString(message.getValue().get("sale"));
	}

	/** One transaction for all requests is much faster than one each, because only one buyer at a time can commit. */
	private void handleSale(UUID saleId, List<MapRecord<String, String, String>> requests) {
		long start = System.nanoTime();
		List<Result> results;
		try {
			results = reservations.reserveAll(saleId, requests.stream().map(ReservationQueue::toRequest).toList());
		}
		catch (RuntimeException e) {
			// Nothing was saved. One request can be the reason, so the others mustn't fail with it.
			log.warn("A batch of {} requests for sale {} failed, trying each alone: {}", requests.size(), saleId,
					e.getMessage());
			requests.forEach(request -> handleAlone(saleId, request));
			return;
		}
		metrics.add(results, System.nanoTime() - start);
		answer(requests, results);
	}

	private void handleAlone(UUID saleId, MapRecord<String, String, String> message) {
		Request request = toRequest(message);
		Result result;
		try {
			result = new Result(metrics.measure(() -> reservations.reserve(saleId, request.userId(), request.key())), null);
		}
		catch (ApiException e) {
			result = new Result(null, e);
		}
		catch (RuntimeException e) {
			// Nothing was decided, for example because the database is down. takeOver() will try it again.
			log.error("Request {} failed and stays in the queue", message.getId(), e);
			return;
		}
		answer(List.of(message), List.of(result));
	}

	private static Request toRequest(MapRecord<String, String, String> message) {
		return new Request(UUID.fromString(message.getValue().get("user")), UUID.fromString(message.getValue().get("key")));
	}

	/** Runs after the database commit. A crash before it repeats the requests, which their keys make harmless. */
	private void answer(List<MapRecord<String, String, String>> requests, List<Result> results) {
		List<String> names = new ArrayList<>(List.of(STREAM));
		List<String> values = new ArrayList<>(List.of(WORKERS, String.valueOf(KEEP_ANSWER.toSeconds())));
		for (int i = 0; i < requests.size(); i++) {
			String ticket = requests.get(i).getId().getValue();
			names.add(answerName(toRequest(requests.get(i)).userId(), ticket));
			values.add(ticket);
			values.add(json.writeValueAsString(toAnswer(results.get(i))));
		}
		redis.ask(r -> r.execute(SAVE_ANSWERS, names, values.toArray()));
	}

	private static Answer toAnswer(Result result) {
		ApiException refusal = result.refusal();
		return refusal == null ? new Answer(result.reservation(), null, null, null)
				: new Answer(null, refusal.code(), refusal.getMessage(), refusal.extra());
	}

	/** The buyer's ID is part of the name, so a ticket is useless to anyone else. */
	private static String answerName(UUID userId, String ticket) {
		return "answer:" + userId + ":" + ticket;
	}

	private static ApiException unknownTicket() {
		return new ApiException(ErrorCode.NOT_FOUND, "This ticket isn't known any more. Send the request again.");
	}
}
