package com.flashsale.catalog;

import java.time.Instant;
import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** What the admin sends to create or edit a draft. A stock of 0 is allowed until publishing. */
record SaleRequest(@NotNull UUID productId, @NotNull @Min(0) Integer totalStock, @NotNull Instant startsAt,
		@NotNull Instant endsAt, @Min(60) @Max(900) Integer holdSeconds, @NotNull Strategy strategy) {

	SaleRequest {
		holdSeconds = holdSeconds == null ? 300 : holdSeconds;
	}
}
