package com.flashsale.common;

import java.util.Map;

/** Thrown anywhere in a request to answer with one of the error codes. */
public class ApiException extends RuntimeException {

	private final ErrorCode code;
	/** Extra fields for the JSON answer, such as the ID of an existing order. */
	private final Map<String, Object> extra;

	public ApiException(ErrorCode code, String detail) {
		this(code, detail, Map.of());
	}

	public ApiException(ErrorCode code, String detail, Map<String, Object> extra) {
		// No stack trace: "sold out" is a normal answer, and recording 9,900 traces would slow a sale down.
		super(detail, null, false, false);
		this.code = code;
		this.extra = extra;
	}

	public static ApiException invalidField(String field, String message) {
		return new ApiException(ErrorCode.VALIDATION_FAILED, "Some fields are invalid.",
				Map.of("errors", Map.of(field, message)));
	}

	public ErrorCode code() {
		return code;
	}

	public Map<String, Object> extra() {
		return extra;
	}
}
