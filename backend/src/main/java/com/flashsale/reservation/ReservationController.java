package com.flashsale.reservation;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import com.flashsale.catalog.Strategy;
import com.flashsale.reservation.ReservationService.SaleRules;

@RestController
class ReservationController {

	record ReservationResponse(UUID orderId, String status, long pricePaise, Instant expiresAt, Instant serverTime) {
	}

	/** The answer of a QUEUE sale until the worker gets to the request. */
	record Ticket(String ticketId) {
	}

	private final ReservationService reservations;
	private final RedisGate gate;
	private final ReservationQueue queue;
	private final LiveMetrics metrics;

	ReservationController(ReservationService reservations, RedisGate gate, ReservationQueue queue, LiveMetrics metrics) {
		this.reservations = reservations;
		this.gate = gate;
		this.queue = queue;
		this.metrics = metrics;
	}

	@PostMapping("/api/sales/{id}/reserve")
	ResponseEntity<?> reserve(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
			@AuthenticationPrincipal Jwt token) {
		UUID buyer = UUID.fromString(token.getSubject());
		SaleRules sale = reservations.rules(id);
		if (sale.strategy() == Strategy.QUEUE) {
			Optional<String> ticket = queue.add(id, buyer, key);
			if (ticket.isPresent()) {
				return waiting(ticket.get());
			}
			// Redis is down, so this request is handled right away below.
		}
		return answer(metrics.measure(() -> sale.strategy() == Strategy.REDIS
				? gate.reserve(id, sale, buyer, key)
				: reservations.reserve(id, buyer, key)));
	}

	/** Gives the same answers as the method above, once the worker has decided. */
	@GetMapping("/api/tickets/{ticketId}")
	ResponseEntity<?> ticket(@PathVariable String ticketId, @AuthenticationPrincipal Jwt token) {
		Optional<Reservation> result = queue.result(UUID.fromString(token.getSubject()), ticketId);
		return result.isPresent() ? answer(result.get()) : waiting(ticketId);
	}

	private static ResponseEntity<Ticket> waiting(String ticketId) {
		return ResponseEntity.accepted().body(new Ticket(ticketId));
	}

	private static ResponseEntity<ReservationResponse> answer(Reservation result) {
		return ResponseEntity.status(result.isNew() ? 201 : 200).body(new ReservationResponse(result.orderId(),
				result.status(), result.pricePaise(), result.expiresAt(), Instant.now()));
	}
}
