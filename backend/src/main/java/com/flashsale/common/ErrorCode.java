package com.flashsale.common;

import org.springframework.http.HttpStatus;

/** The stable codes the frontend reads. Each phase adds the ones it needs from the spec. */
public enum ErrorCode {
	VALIDATION_FAILED(HttpStatus.BAD_REQUEST, "Invalid request"),
	BAD_CREDENTIALS(HttpStatus.UNAUTHORIZED, "Wrong email or password"),
	UNAUTHENTICATED(HttpStatus.UNAUTHORIZED, "Login needed"),
	FORBIDDEN(HttpStatus.FORBIDDEN, "Not allowed"),
	NOT_FOUND(HttpStatus.NOT_FOUND, "Not found"),
	EMAIL_TAKEN(HttpStatus.CONFLICT, "Email already registered"),
	INVALID_SALE_STATE(HttpStatus.CONFLICT, "Not possible in this sale state"),
	SALE_NOT_OPEN(HttpStatus.CONFLICT, "Sale not open"),
	SOLD_OUT(HttpStatus.CONFLICT, "Sold out"),
	ALREADY_ORDERED(HttpStatus.CONFLICT, "Already ordered"),
	IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_CONTENT, "Request ID already used"),
	ORDER_NOT_PAYABLE(HttpStatus.CONFLICT, "Order can't be paid"),
	ORDER_NOT_CANCELLABLE(HttpStatus.CONFLICT, "Order can't be cancelled"),
	PAYMENT_IN_PROGRESS(HttpStatus.CONFLICT, "Payment in progress"),
	BAD_SIGNATURE(HttpStatus.UNAUTHORIZED, "Bad signature"),
	RACE_BUSY(HttpStatus.CONFLICT, "Race running"),
	RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Too many races"),
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong");

	final HttpStatus status;
	final String title;

	ErrorCode(HttpStatus status, String title) {
		this.status = status;
		this.title = title;
	}
}
