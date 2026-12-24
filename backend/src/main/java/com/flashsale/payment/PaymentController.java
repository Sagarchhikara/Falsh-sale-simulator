package com.flashsale.payment;

import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;

import tools.jackson.databind.json.JsonMapper;

@RestController
class PaymentController {

	record PaymentRequest(@NotNull PaymentGateway.Outcome outcome) {
	}

	enum CallbackStatus {
		SUCCEEDED, FAILED
	}

	record Callback(String gatewayRef, CallbackStatus status) {
	}

	private final PaymentService payments;
	private final CallbackSignature signature;
	private final JsonMapper json;

	PaymentController(PaymentService payments, CallbackSignature signature, JsonMapper json) {
		this.payments = payments;
		this.signature = signature;
		this.json = json;
	}

	@PostMapping("/api/orders/{id}/payments")
	@ResponseStatus(HttpStatus.ACCEPTED)
	void pay(@AuthenticationPrincipal Jwt token, @PathVariable UUID id, @Valid @RequestBody PaymentRequest request) {
		payments.start(UUID.fromString(token.getSubject()), id, request.outcome());
	}

	/** Takes the body as text, because the signature covers its exact characters. */
	@PostMapping("/api/webhooks/payments")
	void callback(@RequestHeader(name = "X-Timestamp", required = false) String timestamp,
			@RequestHeader(name = "X-Signature", required = false) String sent, @RequestBody String body) {
		if (!signature.isValid(timestamp, sent, body)) {
			throw new ApiException(ErrorCode.BAD_SIGNATURE, "The callback signature is wrong or too old.");
		}
		Callback callback = json.readValue(body, Callback.class);
		payments.settle(callback.gatewayRef(), callback.status() == CallbackStatus.SUCCEEDED);
	}
}
