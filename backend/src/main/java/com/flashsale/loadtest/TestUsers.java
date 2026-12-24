package com.flashsale.loadtest;

import java.util.List;
import java.util.UUID;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.flashsale.common.Tokens;

/** Buyers for load tests. Their password hash is "!", which no password matches, so nobody can log in as one. */
@Component
@Profile("loadtest")
class TestUsers {

	static final int COUNT = 10_000;

	private final JdbcClient jdbc;
	private final Tokens tokens;

	TestUsers(JdbcClient jdbc, Tokens tokens) {
		this.jdbc = jdbc;
		this.tokens = tokens;
	}

	/** Ready-made tokens, because logging in during a run would measure BCrypt and not the stock handling. */
	List<String> tokens(int count) {
		jdbc.sql("""
				INSERT INTO users (email, password_hash, role)
				SELECT 'loadtest-' || n || '@test.invalid', '!', 'BUYER' FROM generate_series(1, :count) n
				ON CONFLICT (email) DO NOTHING
				""")
				.param("count", count)
				.update();
		return jdbc.sql("""
				SELECT u.id
				FROM generate_series(1, :count) n
				JOIN users u ON u.email = 'loadtest-' || n || '@test.invalid'
				""")
				.param("count", count)
				.query(UUID.class)
				.list()
				.stream()
				.map(id -> tokens.create(id, "BUYER"))
				.toList();
	}
}
