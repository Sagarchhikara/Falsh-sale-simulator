package com.flashsale.reservation;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
class ReservationController {

	record ReservationResponse(UUID orderId, String status, long pricePaise, Instant expiresAt, Instant serverTime) {
	}

	private final ReservationService reservations;
	private final LiveMetrics metrics;

	ReservationController(ReservationService reservations, LiveMetrics metrics) {
		this.reservations = reservations;
		this.metrics = metrics;
	}

	@PostMapping("/api/sales/{id}/reserve")
	ResponseEntity<ReservationResponse> reserve(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
			@AuthenticationPrincipal Jwt token) {
		Reservation result = metrics.measure(
				() -> reservations.reserve(id, UUID.fromString(token.getSubject()), key));
		return ResponseEntity.status(result.isNew() ? 201 : 200).body(new ReservationResponse(result.orderId(),
				result.status(), result.pricePaise(), result.expiresAt(), Instant.now()));
	}
}
