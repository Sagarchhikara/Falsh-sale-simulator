package com.flashsale.common;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/** Creates login tokens. */
@Component
public class Tokens {

	private static final Duration LIFETIME = Duration.ofHours(2);

	private final JwtEncoder encoder;

	Tokens(JwtEncoder encoder) {
		this.encoder = encoder;
	}

	public String create(UUID userId, String role) {
		Instant now = Instant.now();
		JwtClaimsSet claims = JwtClaimsSet.builder()
				.subject(userId.toString())
				.claim("role", role)
				.issuedAt(now)
				.expiresAt(now.plus(LIFETIME))
				.build();
		JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
		return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
	}
}
