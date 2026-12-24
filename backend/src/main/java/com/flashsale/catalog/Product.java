package com.flashsale.catalog;

import java.util.UUID;

record Product(UUID id, String name, String description, String imageUrl, long pricePaise) {
}
