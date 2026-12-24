package com.flashsale.common;

import java.util.Map;
import java.util.TreeMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** Turns every exception into the problem-details JSON described in the spec. */
@RestControllerAdvice
class ErrorHandler extends ResponseEntityExceptionHandler {

	private static final Logger log = LoggerFactory.getLogger(ErrorHandler.class);

	@ExceptionHandler
	ResponseEntity<Object> handle(ApiException e) {
		return answer(e.code, e.code.status, e.getMessage(), e.fieldErrors);
	}

	@ExceptionHandler
	ResponseEntity<Object> handle(AuthenticationException e) {
		return answer(ErrorCode.UNAUTHENTICATED, "Your login is missing or has expired.");
	}

	@ExceptionHandler
	ResponseEntity<Object> handle(AccessDeniedException e) {
		return answer(ErrorCode.FORBIDDEN, "Your account can't do this.");
	}

	@ExceptionHandler
	ResponseEntity<Object> handle(Exception e) {
		log.error("Unexpected failure", e);
		return answer(ErrorCode.INTERNAL_ERROR, "Please try again.");
	}

	@Override
	protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e,
			HttpHeaders headers, HttpStatusCode status, WebRequest request) {
		Map<String, String> fieldErrors = new TreeMap<>();
		e.getFieldErrors().forEach(error -> fieldErrors.putIfAbsent(error.getField(), error.getDefaultMessage()));
		return answer(ErrorCode.VALIDATION_FAILED, status, "Some fields are invalid.", fieldErrors);
	}

	/** Errors that Spring finds itself, such as broken JSON, an unknown URL or a wrong HTTP method. */
	@Override
	protected ResponseEntity<Object> handleExceptionInternal(Exception e, Object body, HttpHeaders headers,
			HttpStatusCode status, WebRequest request) {
		if (status.is5xxServerError()) {
			return handle(e);
		}
		ErrorCode code = status.value() == 404 ? ErrorCode.NOT_FOUND : ErrorCode.VALIDATION_FAILED;
		return answer(code, status, "The server couldn't find or understand this request.", Map.of());
	}

	private ResponseEntity<Object> answer(ErrorCode code, String detail) {
		return answer(code, code.status, detail, Map.of());
	}

	private ResponseEntity<Object> answer(ErrorCode code, HttpStatusCode status, String detail,
			Map<String, String> fieldErrors) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
		problem.setTitle(code.title);
		problem.setProperty("code", code);
		problem.setProperty("requestId", MDC.get(RequestIdFilter.KEY));
		if (!fieldErrors.isEmpty()) {
			problem.setProperty("errors", fieldErrors);
		}
		return ResponseEntity.status(status).body(problem);
	}
}
