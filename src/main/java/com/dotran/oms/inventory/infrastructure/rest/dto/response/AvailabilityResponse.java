package com.dotran.oms.inventory.infrastructure.rest.dto.response;

import java.util.List;
import java.util.UUID;

/** What of a cart can be bought now (ADR 0011): one entry per requested store, in request order. Indicative. */
public record AvailabilityResponse(List<StoreItems> stores) {

    public record StoreItems(UUID merchantId, UUID storeId, List<Item> skus) {
    }

    /**
     * One per distinct requested code, in request order. {@code available} is 0..99, never the exact number above; the facts
     * are null when {@code found = false} (no such row for this merchant, store and code).
     */
    public record Item(String sku, boolean found, UUID productId, Boolean orderable, Integer available) {
    }
}
