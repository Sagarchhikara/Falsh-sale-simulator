package com.flashsale.loadtest;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flashsale.catalog.CatalogService;
import com.flashsale.catalog.CatalogService.SaleStats;
import com.flashsale.reservation.LiveMetrics;

/** Takes one sample per second. Keeps the last 60 for the dashboard, and all of them for the run in progress. */
@RestController
class LiveView {

	/** The stock fields are null while no test run is active. */
	record Sample(Instant time, long requests, long reserved, long soldOut, long errors, double p95Ms,
			Integer availableStock, Integer oversoldBy) {
	}

	record ActiveRun(UUID id, UUID saleId, String scenario, String strategy) {
	}

	record Live(ActiveRun activeRun, List<Sample> samples) {
	}

	private final LiveMetrics metrics;
	private final CatalogService catalog;

	// "synchronized" here only protects these display lists. Stock is protected by PostgreSQL alone.
	private final Deque<Sample> lastMinute = new ArrayDeque<>();
	private List<Sample> runSamples = new ArrayList<>();
	private ActiveRun activeRun;

	LiveView(LiveMetrics metrics, CatalogService catalog) {
		this.metrics = metrics;
		this.catalog = catalog;
	}

	@GetMapping("/api/admin/metrics/live")
	synchronized Live live() {
		return new Live(activeRun, List.copyOf(lastMinute));
	}

	synchronized void start(ActiveRun run) {
		activeRun = run;
		runSamples = new ArrayList<>();
	}

	/** Ends the run and returns its samples, or an empty list if the app restarted during the run. */
	synchronized List<Sample> finish(UUID runId) {
		if (activeRun == null || !activeRun.id().equals(runId)) {
			return List.of();
		}
		addSample();
		activeRun = null;
		return runSamples;
	}

	@Scheduled(fixedRate = 1000)
	synchronized void addSample() {
		var counts = metrics.next();
		SaleStats stock = activeRun == null ? null : catalog.stats(activeRun.saleId());
		var sample = new Sample(Instant.now(), counts.requests(), counts.reserved(), counts.soldOut(), counts.errors(),
				counts.p95Ms(), stock == null ? null : stock.available(), stock == null ? null : stock.oversoldBy());
		lastMinute.addLast(sample);
		if (lastMinute.size() > 60) {
			lastMinute.removeFirst();
		}
		if (activeRun != null) {
			runSamples.add(sample);
		}
	}
}
