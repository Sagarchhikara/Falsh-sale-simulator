package com.flashsale.order;

import java.util.UUID;

/** Tells Redis that a buyer's hold is over. key is the request that made the hold. Sent for REDIS sales only. */
public record HoldEnded(UUID saleId, UUID userId, UUID key) {
}
