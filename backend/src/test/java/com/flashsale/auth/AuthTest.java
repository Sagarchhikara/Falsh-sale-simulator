package com.flashsale.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Base64;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.HttpMethod;

import com.flashsale.IntegrationTest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class AuthTest extends IntegrationTest {

	private static final String PASSWORD = "correct horse";

	@Test
	void registeringCleansTheEmailHashesThePasswordAndAlwaysCreatesABuyer() {
		String email = newEmail();

		Reply reply = post("/api/auth/register", null,
				Map.of("email", "  " + email.toUpperCase() + " ", "password", PASSWORD, "role", "ADMIN"));

		assertThat(reply.status()).isEqualTo(201);
		assertThat(reply.text("email")).isEqualTo(email);
		assertThat(reply.text("role")).isEqualTo("BUYER");
		assertThat(reply.body().toString()).doesNotContainIgnoringCase("password");
		Map<String, Object> row = jdbc.sql("SELECT role, password_hash FROM users WHERE email = :email")
				.param("email", email).query().singleRow();
		assertThat(row.get("role")).isEqualTo("BUYER");
		assertThat((String) row.get("password_hash")).startsWith("$2").doesNotContain(PASSWORD);
	}

	@Test
	void theSameEmailInAnotherCaseIsTaken() {
		String email = newEmail();
		register(email, PASSWORD);

		Reply second = register(email.toUpperCase(), PASSWORD);

		assertThat(second.status()).isEqualTo(409);
		assertThat(second.text("code")).isEqualTo("EMAIL_TAKEN");
	}

	@Test
	void badInputIsRefusedAndNamesTheField() {
		// BCrypt reads at most 72 bytes. "é" is 2 bytes, so 40 of them are too long although 40 characters aren't.
		for (String password : new String[] { "1234567", "x".repeat(73), "é".repeat(40) }) {
			Reply reply = register(newEmail(), password);
			assertThat(reply.status()).isEqualTo(400);
			assertThat(reply.text("code")).isEqualTo("VALIDATION_FAILED");
			assertThat(reply.body().path("errors").has("password")).isTrue();
		}
		assertThat(register("not-an-email", PASSWORD).body().path("errors").has("email")).isTrue();
		assertThat(register(newEmail(), "1234567").body().path("errors").path("password").asString())
				.isEqualTo("must have at least 8 characters");
		assertThat(post("/api/auth/register", null, Map.of()).status()).isEqualTo(400);
		// PostgreSQL can't store the character 0, so it must be refused before it gets there.
		assertThat(tryLogin("a\0b@example.com", PASSWORD).status()).isEqualTo(400);
	}

	@Test
	void wrongPasswordAndUnknownEmailReturnTheSameError() {
		String email = newEmail();
		register(email, PASSWORD);

		Reply wrongPassword = tryLogin(email, "wrong password");
		Reply unknownEmail = tryLogin(newEmail(), PASSWORD);

		assertThat(wrongPassword.status()).isEqualTo(401);
		assertThat(wrongPassword.text("code")).isEqualTo("BAD_CREDENTIALS");
		assertThat(unknownEmail.status()).isEqualTo(401);
		assertThat(withoutRequestId(unknownEmail)).isEqualTo(withoutRequestId(wrongPassword));
		assertThat(tryLogin(email, "x".repeat(100)).status()).isEqualTo(401);
	}

	@Test
	void theTokenLastsTwoHoursAndCarriesTheUserIdAndRole() {
		String email = newEmail();
		String id = register(email, PASSWORD).text("id");

		String token = login(" " + email.toUpperCase(), PASSWORD);

		JsonNode claims = JsonMapper.shared().readTree(Base64.getUrlDecoder().decode(token.split("\\.")[1]));
		assertThat(claims.path("sub").asString()).isEqualTo(id);
		assertThat(claims.path("role").asString()).isEqualTo("BUYER");
		assertThat(claims.path("exp").asLong() - claims.path("iat").asLong()).isEqualTo(2 * 60 * 60);

		Reply me = get("/api/me", token);
		assertThat(me.status()).isEqualTo(200);
		assertThat(me.text("id")).isEqualTo(id);
		assertThat(me.text("email")).isEqualTo(email);
	}

	@Test
	void aMissingOrForgedTokenIsRefused() {
		String email = newEmail();
		register(email, PASSWORD);
		String[] parts = login(email, PASSWORD).split("\\.");
		String claims = new String(Base64.getUrlDecoder().decode(parts[1])).replace("BUYER", "ADMIN");
		String forged = parts[0] + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(claims.getBytes())
				+ "." + parts[2];

		for (Reply reply : new Reply[] { get("/api/me", null), get("/api/admin/sales", forged) }) {
			assertThat(reply.status()).isEqualTo(401);
			assertThat(reply.text("code")).isEqualTo("UNAUTHENTICATED");
		}
	}

	@ParameterizedTest
	@CsvSource({
			"GET, /api/admin/products", "POST, /api/admin/products",
			"GET, /api/admin/sales", "POST, /api/admin/sales",
			"PUT, /api/admin/sales/7f0c5a52-6d0e-4b8e-9a51-0f4f6f0f7c11",
			"POST, /api/admin/sales/7f0c5a52-6d0e-4b8e-9a51-0f4f6f0f7c11/publish",
			"POST, /api/admin/sales/7f0c5a52-6d0e-4b8e-9a51-0f4f6f0f7c11/pause",
			"POST, /api/admin/sales/7f0c5a52-6d0e-4b8e-9a51-0f4f6f0f7c11/resume",
			"POST, /api/admin/sales/7f0c5a52-6d0e-4b8e-9a51-0f4f6f0f7c11/end" })
	void aBuyerGets403FromEveryAdminEndpoint(String method, String path) {
		String email = newEmail();
		register(email, PASSWORD);
		Object body = method.equals("GET") ? null : Map.of();

		Reply buyer = call(HttpMethod.valueOf(method), path, login(email, PASSWORD), body);
		Reply anonymous = call(HttpMethod.valueOf(method), path, null, body);

		assertThat(buyer.status()).isEqualTo(403);
		assertThat(buyer.text("code")).isEqualTo("FORBIDDEN");
		assertThat(anonymous.status()).isEqualTo(401);
	}

	@Test
	void theAdminFromTheEnvironmentCanLogIn() {
		String token = adminToken();

		assertThat(get("/api/me", token).text("role")).isEqualTo("ADMIN");
		assertThat(get("/api/admin/sales", token).status()).isEqualTo(200);
	}

	private Reply register(String email, String password) {
		return post("/api/auth/register", null, Map.of("email", email, "password", password));
	}

	private Reply tryLogin(String email, String password) {
		return post("/api/auth/login", null, Map.of("email", email, "password", password));
	}

	private static String newEmail() {
		return "buyer-" + UUID.randomUUID() + "@example.com";
	}

	private static String withoutRequestId(Reply reply) {
		assertThat(reply.text("requestId")).isNotBlank();
		return reply.body().toString().replace(reply.text("requestId"), "");
	}
}
