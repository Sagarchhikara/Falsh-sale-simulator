package com.flashsale.order;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.flashsale.common.ApiException;

@RestController
@RequestMapping("/api/orders")
class OrderController {

	private static final int PAGE_SIZE = 20;

	record PaymentResponse(String status) {
	}

	record OrderResponse(UUID id, UUID saleId, String productName, String productImageUrl, String status,
			long pricePaise, Instant expiresAt, Instant paidAt, Instant createdAt, PaymentResponse payment,
			Instant serverTime) {
	}

	record OrderPage(List<OrderResponse> orders, boolean hasMore) {
	}

	private final OrderService orders;

	OrderController(OrderService orders) {
		this.orders = orders;
	}

	@GetMapping
	OrderPage list(@AuthenticationPrincipal Jwt token, @RequestParam(required = false) UUID saleId,
			@RequestParam(defaultValue = "0") int page) {
		if (page < 0 || page > 100_000) {
			throw ApiException.invalidField("page", "must be between 0 and 100000");
		}
		// Reads one more than a page, only to learn whether there is a next page.
		List<Order> found = orders.list(buyer(token), saleId, page * PAGE_SIZE, PAGE_SIZE + 1);
		return new OrderPage(found.stream().limit(PAGE_SIZE).map(OrderController::response).toList(),
				found.size() > PAGE_SIZE);
	}

	@GetMapping("/{id}")
	OrderResponse one(@AuthenticationPrincipal Jwt token, @PathVariable UUID id) {
		return response(orders.one(buyer(token), id));
	}

	@PostMapping("/{id}/cancel")
	OrderResponse cancel(@AuthenticationPrincipal Jwt token, @PathVariable UUID id) {
		return response(orders.cancel(buyer(token), id));
	}

	private static UUID buyer(Jwt token) {
		return UUID.fromString(token.getSubject());
	}

	private static OrderResponse response(Order order) {
		return new OrderResponse(order.id(), order.saleId(), order.productName(), order.productImageUrl(),
				order.status(), order.pricePaise(), order.expiresAt(), order.paidAt(), order.createdAt(),
				order.paymentStatus() == null ? null : new PaymentResponse(order.paymentStatus()), Instant.now());
	}
}
