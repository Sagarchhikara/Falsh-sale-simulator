package com.flashsale.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpMethod;

import com.flashsale.IntegrationTest;

class SaleTest extends IntegrationTest {

	private static final Instant NOW = Instant.now();

	private String admin;
	private String productId;

	@BeforeEach
	void createProduct() {
		admin = adminToken();
		Reply product = post("/api/admin/products", admin, Map.of("name", "Mechanical Keyboard",
				"description", "75% layout", "imageUrl", "/images/keyboard.webp", "pricePaise", 249900));
		assertThat(product.status()).isEqualTo(201);
		productId = product.text("id");
	}

	@Test
	void productsAreListedAndNeedAPriceAboveZero() {
		assertThat(get("/api/admin/products", admin).body().toString()).contains(productId);

		Reply free = post("/api/admin/products", admin,
				Map.of("name", "Free", "description", "x", "imageUrl", "/x.webp", "pricePaise", 0));
		assertThat(free.status()).isEqualTo(400);
		assertThat(free.body().path("errors").has("pricePaise")).isTrue();
	}

	@Test
	void aSaleStartsAsADraftAndCanBeEditedOnlyWhileItIsOne() {
		Reply created = createSale(Map.of());
		String path = "/api/admin/sales/" + created.text("id");
		assertThat(created.status()).isEqualTo(201);
		assertThat(created.text("status")).isEqualTo("DRAFT");
		assertThat(created.body().path("holdSeconds").asInt()).isEqualTo(300);

		Reply edited = call(HttpMethod.PUT, path, admin, sale(Map.of("totalStock", 50)));
		assertThat(edited.status()).isEqualTo(200);
		assertThat(edited.body().path("totalStock").asInt()).isEqualTo(50);
		assertThat(edited.body().path("availableStock").asInt()).isEqualTo(50);

		assertThat(post(path + "/publish", admin, null).status()).isEqualTo(200);
		Reply late = call(HttpMethod.PUT, path, admin, sale(Map.of("totalStock", 999)));
		assertThat(late.status()).isEqualTo(409);
		assertThat(late.text("code")).isEqualTo("INVALID_SALE_STATE");
		assertThat(jdbc.sql("SELECT total_stock FROM sales WHERE id = :id").param("id", id(created))
				.query(Integer.class).single()).isEqualTo(50);
	}

	@Test
	void publishingFailsWithoutStock() {
		String path = "/api/admin/sales/" + createSale(Map.of("totalStock", 0)).text("id");

		Reply publish = post(path + "/publish", admin, null);

		assertThat(publish.status()).isEqualTo(400);
		assertThat(publish.body().path("errors").has("totalStock")).isTrue();
		assertThat(publish.text("detail")).isEqualTo("Stock must be at least 1 to publish.");
	}

	@Test
	void aSaleThatEndsBeforeItStartsCanNeverReachPublishing() {
		Map<String, Object> sameTime = Map.of("endsAt", NOW.minusSeconds(60).toString());
		String path = "/api/admin/sales/" + createSale(Map.of()).text("id");

		for (Reply reply : List.of(createSale(sameTime), call(HttpMethod.PUT, path, admin, sale(sameTime)))) {
			assertThat(reply.status()).isEqualTo(400);
			assertThat(reply.body().path("errors").has("endsAt")).isTrue();
		}
	}

	@Test
	void badSaleInputIsRefused() {
		for (Map<String, Object> bad : List.<Map<String, Object>>of(
				Map.of("strategy", "NAIVE"), Map.of("strategy", "MAGIC"), Map.of("holdSeconds", 59),
				Map.of("holdSeconds", 901), Map.of("totalStock", -1), Map.of("startsAt", "tomorrow"),
				Map.of("productId", UUID.randomUUID().toString()))) {
			Reply reply = createSale(bad);
			assertThat(reply.status()).as(bad.toString()).isEqualTo(400);
			assertThat(reply.text("code")).isEqualTo("VALIDATION_FAILED");
		}
	}

	@Test
	void onlyTheAllowedStatusChangesWork() {
		String path = "/api/admin/sales/" + createSale(Map.of()).text("id");

		assertRefused(path, "pause", "resume", "end");
		assertMovesTo(path, "publish", "PUBLISHED");
		assertRefused(path, "publish", "resume");
		assertMovesTo(path, "pause", "PAUSED");
		assertRefused(path, "publish", "pause");
		assertMovesTo(path, "resume", "PUBLISHED");
		assertMovesTo(path, "end", "ENDED");
		assertRefused(path, "publish", "pause", "resume", "end");
	}

	@Test
	void aSaleThatDoesNotExistIs404() {
		String path = "/api/admin/sales/" + UUID.randomUUID();

		assertThat(post(path + "/publish", admin, null).status()).isEqualTo(404);
		assertThat(call(HttpMethod.PUT, path, admin, sale(Map.of())).status()).isEqualTo(404);
		assertThat(get("/api/sales/" + UUID.randomUUID(), null).text("code")).isEqualTo("NOT_FOUND");
	}

	@Test
	void theDatabaseItselfRefusesBrokenSales() {
		UUID id = id(createSale(Map.of()));

		for (String change : List.of("strategy = 'NAIVE'", "available_stock = -1", "available_stock = total_stock + 1",
				"ends_at = starts_at")) {
			assertThatThrownBy(() -> jdbc.sql("UPDATE sales SET " + change + " WHERE id = :id").param("id", id).update())
					.as(change).isInstanceOf(DataIntegrityViolationException.class);
		}
	}

	@Test
	void thePublicPageShowsThePhaseAndServerTime() {
		String upcoming = published(Map.of("startsAt", NOW.plusSeconds(3600).toString()));
		String open = published(Map.of());
		String soldOut = published(Map.of());
		jdbc.sql("UPDATE sales SET available_stock = 0 WHERE id = :id").param("id", UUID.fromString(soldOut)).update();
		String paused = published(Map.of());
		post("/api/admin/sales/" + paused + "/pause", admin, null);
		String ended = published(Map.of());
		post("/api/admin/sales/" + ended + "/end", admin, null);
		String timeOver = published(Map.of("startsAt", NOW.minusSeconds(100).toString(),
				"endsAt", NOW.minusSeconds(50).toString()));

		awaitPhase(upcoming, "UPCOMING");
		awaitPhase(open, "OPEN");
		awaitPhase(soldOut, "SOLD_OUT");
		awaitPhase(paused, "PAUSED");
		awaitPhase(ended, "ENDED");
		awaitPhase(timeOver, "ENDED");

		Reply sale = get("/api/sales/" + open, null);
		assertThat(sale.body().path("product").path("name").asString()).isEqualTo("Mechanical Keyboard");
		assertThat(sale.body().path("pricePaise").asLong()).isEqualTo(249900);
		assertThat(sale.body().path("availableStock").asInt()).isEqualTo(100);
		assertThat(Instant.parse(sale.text("serverTime"))).isBetween(Instant.now().minusSeconds(5), Instant.now());

		String list = get("/api/sales", null).body().toString();
		assertThat(list).contains(upcoming, open).doesNotContain(paused, ended, timeOver);
	}

	@Test
	void draftsAndRaceSalesAreHidden() {
		String draft = createSale(Map.of()).text("id");
		String race = published(Map.of());
		jdbc.sql("UPDATE sales SET purpose = 'RACE' WHERE id = :id").param("id", UUID.fromString(race)).update();
		// Once a sale published later is visible, the copy in memory is newer than both changes above.
		awaitPhase(published(Map.of()), "OPEN");

		assertThat(get("/api/sales/" + draft, null).status()).isEqualTo(404);
		assertThat(get("/api/sales/" + race, null).status()).isEqualTo(404);
		assertThat(get("/api/sales", null).body().toString()).doesNotContain(draft, race);
		assertThat(get("/api/admin/sales", admin).body().toString()).contains(draft).doesNotContain(race);
	}

	private Map<String, Object> sale(Map<String, Object> changes) {
		Map<String, Object> sale = new HashMap<>(Map.of("productId", productId, "totalStock", 100,
				"startsAt", NOW.minusSeconds(60).toString(), "endsAt", NOW.plusSeconds(7200).toString(),
				"strategy", "ATOMIC"));
		sale.putAll(changes);
		return sale;
	}

	private Reply createSale(Map<String, Object> changes) {
		return post("/api/admin/sales", admin, sale(changes));
	}

	private String published(Map<String, Object> changes) {
		String id = createSale(changes).text("id");
		assertMovesTo("/api/admin/sales/" + id, "publish", "PUBLISHED");
		return id;
	}

	private void assertMovesTo(String path, String action, String status) {
		Reply reply = post(path + "/" + action, admin, null);
		assertThat(reply.status()).isEqualTo(200);
		assertThat(reply.text("status")).isEqualTo(status);
	}

	private void assertRefused(String path, String... actions) {
		for (String action : actions) {
			Reply reply = post(path + "/" + action, admin, null);
			assertThat(reply.status()).as(action).isEqualTo(409);
			assertThat(reply.text("code")).isEqualTo("INVALID_SALE_STATE");
		}
	}

	private void awaitPhase(String id, String phase) {
		await().atMost(Duration.ofSeconds(5)).untilAsserted(
				() -> assertThat(get("/api/sales/" + id, null).text("phase")).isEqualTo(phase));
	}

	private static UUID id(Reply reply) {
		return UUID.fromString(reply.text("id"));
	}
}
