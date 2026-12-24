package com.flashsale.auth;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;
import com.flashsale.common.Tokens;

@Service
class UserService {

	private static final int BCRYPT_MAX_BYTES = 72;

	private final JdbcClient jdbc;
	private final PasswordEncoder passwords;
	private final Tokens tokens;
	private final String hashForUnknownEmails;

	UserService(JdbcClient jdbc, PasswordEncoder passwords, Tokens tokens) {
		this.jdbc = jdbc;
		this.passwords = passwords;
		this.tokens = tokens;
		this.hashForUnknownEmails = passwords.encode(UUID.randomUUID().toString());
	}

	User register(String email, String password) {
		return insert(email, password, Role.BUYER)
				.orElseThrow(() -> new ApiException(ErrorCode.EMAIL_TAKEN, "An account with this email already exists."));
	}

	/** Returns empty if the email is taken. The unique constraint decides, so two parallel requests can't both win. */
	Optional<User> insert(String email, String password, Role role) {
		if (password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
			throw ApiException.invalidField("password", "must be at most 72 bytes");
		}
		return jdbc.sql("""
				INSERT INTO users (email, password_hash, role)
				VALUES (:email, :hash, :role)
				ON CONFLICT (email) DO NOTHING
				RETURNING id, email, password_hash, role
				""")
				.param("email", email)
				.param("hash", passwords.encode(password))
				.param("role", role.name())
				.query(User.class)
				.optional();
	}

	String login(String email, String password) {
		Optional<User> user = byEmail(email);
		// Checks a hash even for an unknown email. Otherwise the faster answer would reveal which emails exist.
		boolean matches = passwords.matches(password, user.map(User::passwordHash).orElse(hashForUnknownEmails));
		if (user.isEmpty() || !matches) {
			throw new ApiException(ErrorCode.BAD_CREDENTIALS, "The email or password is wrong.");
		}
		return tokens.create(user.get().id(), user.get().role().name());
	}

	User byId(UUID id) {
		return jdbc.sql("SELECT id, email, password_hash, role FROM users WHERE id = :id")
				.param("id", id)
				.query(User.class)
				.optional()
				.orElseThrow(() -> new ApiException(ErrorCode.UNAUTHENTICATED, "This account no longer exists."));
	}

	Optional<User> byEmail(String email) {
		return jdbc.sql("SELECT id, email, password_hash, role FROM users WHERE email = :email")
				.param("email", email)
				.query(User.class)
				.optional();
	}
}
