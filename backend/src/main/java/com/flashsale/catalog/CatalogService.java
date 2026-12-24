package com.flashsale.catalog;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;

/** Products and sales. Each status rule sits in the WHERE clause, so parallel requests can't break it. */
@Service
public class CatalogService {

	private static final UUID TEST_PRODUCT = new UUID(0, 1);

	private static final String SELECT_SALE = """
			SELECT s.id, s.product_id, p.name AS product_name, p.description AS product_description,
			       p.image_url AS product_image_url, p.price_paise, s.total_stock, s.available_stock,
			       s.starts_at, s.ends_at, s.hold_seconds, s.status, s.strategy
			FROM sales s
			JOIN products p ON p.id = s.product_id
			""";

	private final JdbcClient jdbc;

	CatalogService(JdbcClient jdbc) {
		this.jdbc = jdbc;
	}

	List<Product> products() {
		return jdbc.sql("SELECT id, name, description, image_url, price_paise FROM products WHERE id <> :hidden ORDER BY created_at DESC")
				.param("hidden", TEST_PRODUCT)
				.query(Product.class)
				.list();
	}

	Product createProduct(String name, String description, String imageUrl, long pricePaise) {
		return jdbc.sql("""
				INSERT INTO products (name, description, image_url, price_paise)
				VALUES (:name, :description, :imageUrl, :pricePaise)
				RETURNING id, name, description, image_url, price_paise
				""")
				.param("name", name)
				.param("description", description)
				.param("imageUrl", imageUrl)
				.param("pricePaise", pricePaise)
				.query(Product.class)
				.single();
	}

	/** An open sale outside the shop, for a race or a load test. */
	public UUID createTestSale(String purpose, Strategy strategy, int stock, int holdSeconds) {
		return jdbc.sql("""
				INSERT INTO sales (product_id, total_stock, available_stock, starts_at, ends_at, hold_seconds, status,
				                   strategy, purpose)
				VALUES (:product, :stock, :stock, now(), now() + interval '1 hour', :holdSeconds, 'PUBLISHED',
				        :strategy, :purpose)
				RETURNING id
				""")
				.param("product", TEST_PRODUCT)
				.param("stock", stock)
				.param("holdSeconds", holdSeconds)
				.param("strategy", strategy.name())
				.param("purpose", purpose)
				.query(UUID.class)
				.single();
	}

	/** The stock rule from the spec for one sale. A difference other than 0 means units were oversold or lost. */
	public record SaleStats(int total, int available, int held, int paid, int expired, int cancelled) {

		@JsonProperty
		public int oversoldBy() {
			return Math.max(0, held + paid - total);
		}

		@JsonProperty
		public int difference() {
			return total - available - held - paid;
		}
	}

	public SaleStats stats(UUID saleId) {
		return jdbc.sql("""
				SELECT s.total_stock AS total, s.available_stock AS available,
				       count(*) FILTER (WHERE o.status = 'RESERVED') AS held,
				       count(*) FILTER (WHERE o.status = 'PAID') AS paid,
				       count(*) FILTER (WHERE o.status = 'EXPIRED') AS expired,
				       count(*) FILTER (WHERE o.status = 'CANCELLED') AS cancelled
				FROM sales s
				LEFT JOIN orders o ON o.sale_id = s.id
				WHERE s.id = :id
				GROUP BY s.id
				""")
				.param("id", saleId)
				.query(SaleStats.class)
				.optional()
				.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "This sale doesn't exist."));
	}

	List<Sale> adminSales() {
		return jdbc.sql(SELECT_SALE + "WHERE s.purpose = 'SHOP' ORDER BY s.created_at DESC").query(Sale.class).list();
	}

	/** Every sale a buyer may open by its link. */
	List<Sale> publicSales() {
		return jdbc.sql(SELECT_SALE + "WHERE s.purpose = 'SHOP' AND s.status <> 'DRAFT' ORDER BY s.starts_at, s.id")
				.query(Sale.class)
				.list();
	}

	Sale createSale(SaleRequest request) {
		check(request);
		UUID id = jdbc.sql("""
				INSERT INTO sales (product_id, total_stock, available_stock, starts_at, ends_at, hold_seconds,
				                   strategy, purpose)
				VALUES (:productId, :totalStock, :totalStock, :startsAt, :endsAt, :holdSeconds, :strategy, 'SHOP')
				RETURNING id
				""")
				.params(columns(request))
				.query(UUID.class)
				.single();
		return find(id).orElseThrow();
	}

	Sale editDraft(UUID id, SaleRequest request) {
		check(request);
		int changed = jdbc.sql("""
				UPDATE sales
				SET product_id = :productId, total_stock = :totalStock, available_stock = :totalStock,
				    starts_at = :startsAt, ends_at = :endsAt, hold_seconds = :holdSeconds, strategy = :strategy
				WHERE id = :id AND status = 'DRAFT' AND purpose = 'SHOP'
				""")
				.params(columns(request))
				.param("id", id)
				.update();
		Sale sale = require(id);
		if (changed == 0) {
			throw wrongState(sale);
		}
		return sale;
	}

	Sale publish(UUID id) {
		int changed = jdbc.sql("""
				UPDATE sales SET status = 'PUBLISHED'
				WHERE id = :id AND status = 'DRAFT' AND total_stock >= 1 AND purpose <> 'RACE'
				""")
				.param("id", id)
				.update();
		Sale sale = require(id);
		if (changed == 0 && sale.status() == SaleStatus.DRAFT) {
			throw new ApiException(ErrorCode.VALIDATION_FAILED, "Stock must be at least 1 to publish.",
					Map.of("errors", Map.of("totalStock", "must be at least 1 to publish")));
		}
		if (changed == 0) {
			throw wrongState(sale);
		}
		return sale;
	}

	Sale pause(UUID id) {
		return move(id, List.of(SaleStatus.PUBLISHED), SaleStatus.PAUSED);
	}

	Sale resume(UUID id) {
		return move(id, List.of(SaleStatus.PAUSED), SaleStatus.PUBLISHED);
	}

	Sale end(UUID id) {
		return move(id, List.of(SaleStatus.PUBLISHED, SaleStatus.PAUSED), SaleStatus.ENDED);
	}

	private Sale move(UUID id, List<SaleStatus> from, SaleStatus to) {
		int changed = jdbc.sql("""
				UPDATE sales SET status = :to
				WHERE id = :id AND status IN (:from) AND purpose <> 'RACE'
				""")
				.param("id", id)
				.param("from", from.stream().map(Enum::name).toList())
				.param("to", to.name())
				.update();
		Sale sale = require(id);
		if (changed == 0) {
			throw wrongState(sale);
		}
		return sale;
	}

	private Optional<Sale> find(UUID id) {
		return jdbc.sql(SELECT_SALE + "WHERE s.id = :id AND s.purpose <> 'RACE'")
				.param("id", id)
				.query(Sale.class)
				.optional();
	}

	private Sale require(UUID id) {
		return find(id).orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "This sale doesn't exist."));
	}

	private static ApiException wrongState(Sale sale) {
		return new ApiException(ErrorCode.INVALID_SALE_STATE, "This sale is " + sale.status() + ".");
	}

	/** The database refuses the dates and NAIVE too. Checking here first gives a clear message. */
	private void check(SaleRequest request) {
		if (!request.endsAt().isAfter(request.startsAt())) {
			throw ApiException.invalidField("endsAt", "must be after the start time");
		}
		if (request.strategy() == Strategy.NAIVE) {
			throw ApiException.invalidField("strategy", "NAIVE is not allowed for shop sales");
		}
		boolean productExists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM products WHERE id = :id)")
				.param("id", request.productId())
				.query(Boolean.class)
				.single();
		if (!productExists) {
			throw ApiException.invalidField("productId", "doesn't exist");
		}
	}

	private static Map<String, Object> columns(SaleRequest request) {
		// PostgreSQL's driver accepts OffsetDateTime for timestamptz, but not Instant.
		return Map.of(
				"productId", request.productId(),
				"totalStock", request.totalStock(),
				"startsAt", request.startsAt().atOffset(ZoneOffset.UTC),
				"endsAt", request.endsAt().atOffset(ZoneOffset.UTC),
				"holdSeconds", request.holdSeconds(),
				"strategy", request.strategy().name());
	}
}
