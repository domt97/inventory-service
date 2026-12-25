package com.dotran.oms.inventory.application.dto.availability;

import com.dotran.oms.inventory.domain.enums.InventoryStatus;

import java.util.UUID;

/** One stock row as the cart may see it; {@code available} is already cut to 0..{@link #MAX_AVAILABLE}. */
public record AvailabilityRow(UUID storeId, String sku, UUID productId, InventoryStatus status, int available) {

    /** The most of one line (BR-CRT-02): a higher number says nothing more to a cart, so it is never told. */
    public static final int MAX_AVAILABLE = 99;
}
