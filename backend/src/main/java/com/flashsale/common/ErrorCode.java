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
	INTERNAL_ERROR(HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong");

	final HttpStatus status;
	final String title;

	ErrorCode(HttpStatus status, String title) {
		this.status = status;
		this.title = title;
	}
}
