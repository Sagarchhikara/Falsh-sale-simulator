package com.flashsale.common;

import java.nio.charset.StandardCharsets;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

public class Secrets {

	/** Stops the application from starting with a missing or weak secret. */
	public static SecretKey hmacKey(String variable, String value) {
		byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
		if (bytes.length < 32) {
			throw new IllegalStateException(variable + " must be set and at least 32 bytes long. See .env.example.");
		}
		return new SecretKeySpec(bytes, "HmacSHA256");
	}
}
