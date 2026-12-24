package com.flashsale.common;

import java.util.Map;

/** Thrown anywhere in a request to answer with one of the error codes. */
public class ApiException extends RuntimeException {

	final ErrorCode code;
	final Map<String, String> fieldErrors;

	public ApiException(ErrorCode code, String detail) {
		this(code, detail, Map.of());
	}

	private ApiException(ErrorCode code, String detail, Map<String, String> fieldErrors) {
		super(detail);
		this.code = code;
		this.fieldErrors = fieldErrors;
	}

	public static ApiException invalidField(String field, String message) {
		return new ApiException(ErrorCode.VALIDATION_FAILED, "Some fields are invalid.", Map.of(field, message));
	}
}
