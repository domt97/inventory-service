package com.dotran.oms.inventory.application.dto.availability;

import com.dotran.oms.inventory.domain.enums.InventoryStatus;

import java.util.List;
import java.util.UUID;

/** What can be bought now, per requested store in request order (ADR 0011). */
public record AvailabilityDto(List<StoreItems> stores) {

    public record StoreItems(UUID merchantId, UUID storeId, List<Item> skus) {
    }

    /** One per distinct requested code; the facts are null when {@code found = false}. */
    public record Item(String sku, boolean found, UUID productId, Boolean orderable, Integer available) {

        public static Item of(AvailabilityRow row) {
            return new Item(row.sku(), true, row.productId(), row.status() == InventoryStatus.ACTIVE, row.available());
        }

        public static Item notFound(String sku) {
            return new Item(sku, false, null, null, null);
        }
    }
}
