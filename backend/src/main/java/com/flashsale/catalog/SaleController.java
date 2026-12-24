package com.flashsale.catalog;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.flashsale.catalog.Sale.Phase;
import com.flashsale.common.ApiException;
import com.flashsale.common.ErrorCode;

/** The public sale endpoints. They read a copy in memory, so thousands of open pages don't load the database. */
@RestController
@RequestMapping("/api/sales")
class SaleController {

	record ProductResponse(String name, String description, String imageUrl) {
	}

	record SaleResponse(UUID id, ProductResponse product, long pricePaise, int totalStock, int availableStock,
			Phase phase, Instant startsAt, Instant endsAt, Instant serverTime) {
	}

	private final CatalogService catalog;

	/** Replaced as a whole, never changed. "volatile" makes every request thread see the newest list. */
	private volatile List<Sale> copy = List.of();

	SaleController(CatalogService catalog) {
		this.catalog = catalog;
	}

	// shortcut: copies every shop sale ever published, limit it to recent ones if there are thousands
	@Scheduled(fixedDelay = 1000)
	void refresh() {
		copy = catalog.publicSales();
	}

	@GetMapping
	List<SaleResponse> upcomingAndOpen() {
		Instant now = Instant.now();
		return copy.stream()
				.filter(sale -> sale.phaseAt(now) != Phase.ENDED && sale.phaseAt(now) != Phase.PAUSED)
				.map(sale -> response(sale, now))
				.toList();
	}

	@GetMapping("/{id}")
	SaleResponse one(@PathVariable UUID id) {
		return copy.stream()
				.filter(sale -> sale.id().equals(id))
				.findFirst()
				.map(sale -> response(sale, Instant.now()))
				.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND, "This sale doesn't exist."));
	}

	/** The phase uses the time of this request, so a sale opens on time even between two refreshes. */
	private static SaleResponse response(Sale sale, Instant now) {
		return new SaleResponse(sale.id(),
				new ProductResponse(sale.productName(), sale.productDescription(), sale.productImageUrl()),
				sale.pricePaise(), sale.totalStock(), sale.availableStock(), sale.phaseAt(now), sale.startsAt(),
				sale.endsAt(), now);
	}
}
