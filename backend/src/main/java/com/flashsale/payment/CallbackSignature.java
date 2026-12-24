package com.flashsale.payment;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.SecretKey;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.flashsale.common.Secrets;

/** HMAC-SHA256 of the timestamp, a dot and the raw body. Only someone who knows the secret can create it. */
@Component
class CallbackSignature {

	private static final Duration MAX_AGE = Duration.ofMinutes(5);

	private final SecretKey key;

	CallbackSignature(@Value("${PAYMENT_SECRET:}") String secret) {
		this.key = Secrets.hmacKey("PAYMENT_SECRET", secret);
	}

	String sign(String timestamp, String body) {
		try {
			Mac mac = Mac.getInstance(key.getAlgorithm());
			mac.init(key);
			return HexFormat.of().formatHex(mac.doFinal((timestamp + "." + body).getBytes(StandardCharsets.UTF_8)));
		}
		catch (GeneralSecurityException e) {
			throw new IllegalStateException(e);
		}
	}

	boolean isValid(String timestamp, String signature, String body) {
		if (timestamp == null || signature == null || !timestamp.matches("\\d{1,12}")) {
			return false;
		}
		Duration age = Duration.between(Instant.ofEpochSecond(Long.parseLong(timestamp)), Instant.now()).abs();
		// MessageDigest.isEqual always takes the same time, so an attacker can't guess the signature byte by byte.
		return age.compareTo(MAX_AGE) <= 0 && MessageDigest.isEqual(
				sign(timestamp, body).getBytes(StandardCharsets.UTF_8), signature.getBytes(StandardCharsets.UTF_8));
	}
}
