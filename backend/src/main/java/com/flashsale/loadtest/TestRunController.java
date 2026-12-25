package com.flashsale.loadtest;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonRawValue;
import com.flashsale.catalog.CatalogService;
import com.flashsale.catalog.CatalogService.SaleStats;
import com.flashsale.catalog.Strategy;
import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;
import com.flashsale.loadtest.LiveView.ActiveRun;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Exists only when the loadtest profile is on. load/run.sh calls it; the dashboard only reads. */
@RestController
@Profile("loadtest")
@RequestMapping("/api/admin/test-runs")
class TestRunController {

	record StartRequest(@NotBlank String scenario, @NotNull Strategy strategy,
			@NotNull @Min(1) @Max(TestUsers.COUNT) Integer buyers,
			@NotNull @Min(1) @Max(TestUsers.COUNT) Integer stock, @NotNull @Min(5) @Max(900) Integer holdSeconds) {
	}

	record StartResponse(UUID id, UUID saleId, List<String> tokens) {
	}

	/** config, summary and samples are JSON already, so they are passed on as they are. */
	record TestRun(UUID id, UUID saleId, String strategy, @JsonRawValue String config, @JsonRawValue String summary,
			@JsonRawValue String samples, Integer oversoldBy, Instant startedAt, Instant finishedAt) {
	}

	private final JdbcClient jdbc;
	private final CatalogService catalog;
	private final TestUsers users;
	private final LiveView live;
	private final JsonMapper json;

	TestRunController(JdbcClient jdbc, CatalogService catalog, TestUsers users, LiveView live, JsonMapper json) {
		this.jdbc = jdbc;
		this.catalog = catalog;
		this.users = users;
		this.live = live;
		this.json = json;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	StartResponse start(@Valid @RequestBody StartRequest request) {
		List<String> tokens = users.tokens(request.buyers());
		UUID saleId = catalog.createTestSale("LOADTEST", request.strategy(), request.stock(),
				request.holdSeconds());
		UUID id = jdbc.sql("""
				INSERT INTO test_runs (sale_id, strategy, config)
				VALUES (:saleId, :strategy, CAST(:config AS jsonb))
				RETURNING id
				""")
				.param("saleId", saleId)
				.param("strategy", request.strategy().name())
				.param("config", json.writeValueAsString(Map.of("scenario", request.scenario(), "buyers",
						request.buyers(), "stock", request.stock(), "holdSeconds", request.holdSeconds())))
				.query(UUID.class)
				.single();
		live.start(new ActiveRun(id, saleId, request.scenario(), request.strategy().name()));
		return new StartResponse(id, saleId, tokens);
	}

	/** The list leaves out the samples, which can be long. */
	@GetMapping
	List<TestRun> all() {
		return jdbc.sql("""
				SELECT id, sale_id, strategy, config, summary, NULL AS samples, oversold_by, started_at, finished_at
				FROM test_runs
				ORDER BY started_at DESC
				LIMIT 200
				""")
				.query(TestRun.class)
				.list();
	}

	@GetMapping("/{id}")
	TestRun one(@PathVariable UUID id) {
		return jdbc.sql("""
				SELECT id, sale_id, strategy, config, summary, samples, oversold_by, started_at, finished_at
				FROM test_runs
				WHERE id = :id
				""")
				.param("id", id)
				.query(TestRun.class)
				.optional()
				.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "This test run doesn't exist."));
	}

	/** Saves k6's numbers next to what the database says really happened. */
	@PostMapping("/{id}/finish")
	TestRun finish(@PathVariable UUID id, @RequestBody ObjectNode summary) {
		TestRun run = one(id);
		SaleStats stock = catalog.stats(run.saleId());
		summary.set("stock", json.valueToTree(stock));
		summary.set("payments", payments(run.saleId()));
		int changed = jdbc.sql("""
				UPDATE test_runs
				SET summary = CAST(:summary AS jsonb), samples = CAST(:samples AS jsonb), oversold_by = :oversoldBy,
				    finished_at = now()
				WHERE id = :id AND finished_at IS NULL
				""")
				.param("summary", json.writeValueAsString(summary))
				.param("samples", json.writeValueAsString(live.finish(id)))
				.param("oversoldBy", stock.oversoldBy())
				.param("id", id)
				.update();
		if (changed == 0) {
			throw new ApiException(ErrorCode.INVALID_SALE_STATE, "This test run has already finished.");
		}
		return one(id);
	}

	private JsonNode payments(UUID saleId) {
		ObjectNode counts = json.createObjectNode();
		jdbc.sql("""
				SELECT p.status, count(*) AS payments
				FROM payments p
				JOIN orders o ON o.id = p.order_id
				WHERE o.sale_id = :saleId
				GROUP BY p.status
				""")
				.param("saleId", saleId)
				.query(row -> {
					counts.put(row.getString("status"), row.getInt("payments"));
				});
		return counts;
	}
}
