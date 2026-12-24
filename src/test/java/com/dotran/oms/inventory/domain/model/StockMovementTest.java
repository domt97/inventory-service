package com.dotran.oms.inventory.domain.model;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.ReferenceId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.domain.enums.InventoryStatus;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("StockMovement")
class StockMovementTest {

    private Inventory inventory;

    @BeforeEach
    void setUp() {
        MerchantId merchantId = MerchantId.of(UUID.randomUUID());
        StoreId storeId = StoreId.of(UUID.randomUUID());

        inventory = Inventory.builder()
                .id(InventoryId.of(UUID.randomUUID()))
                .merchantId(merchantId)
                .storeId(storeId)
                .productId(ProductId.of(UUID.randomUUID()))
                .sku(SKU.of("SKU-001"))
                .quantity(100L)
                .reservedQuantity(0L)
                .status(InventoryStatus.ACTIVE)
                .build();
    }

    @Test
    @DisplayName("newInstance copies merchant, store and inventory context from inventory")
    void shouldCopyContextFromInventory() {
        StockMovement movement = StockMovement.newInstance(
                inventory, StockMovementType.ADJUSTMENT_IN, 50L, "ORDER", null, "Test reason", UserId.of("kc-lan"), null);

        assertEquals(inventory.getMerchantId(), movement.getMerchantId());
        assertEquals(inventory.getStoreId(), movement.getStoreId());
        assertEquals(inventory.getId(), movement.getInventoryId());
        assertEquals(UserId.of("kc-lan"), movement.getActorUserId());
    }

    @Test
    @DisplayName("newInstance sets movement type, quantity and reason")
    void shouldSetMovementFields() {
        StockMovement movement = StockMovement.newInstance(
                inventory, StockMovementType.SALE, 30L, "ORDER", null, "sale reason", null, null);

        assertEquals(StockMovementType.SALE, movement.getType());
        assertEquals(30L, movement.getQuantity());
        assertEquals("sale reason", movement.getReason());
        assertEquals("ORDER", movement.getReferenceType());
    }

    @Test
    @DisplayName("newInstance sets createdAt timestamp")
    void shouldSetCreatedAt() {
        StockMovement movement = StockMovement.newInstance(
                inventory, StockMovementType.RECEIVE, 10L, null, null, null, null, null);

        assertNotNull(movement.getCreatedAt());
    }

    private StockMovement adjustment(StockMovementType type, long quantity, String referenceType, UUID referenceId, String reason,
                                     String actor) {
        return StockMovement.newInstance(inventory, type, quantity, referenceType,
                referenceId == null ? null : ReferenceId.of(referenceId), reason, UserId.of(actor), UUID.randomUUID());
    }

    @Test
    @DisplayName("sameAdjustmentAs: everything the client sent counts, not the actor, the key or the time")
    void shouldCompareWhatTheClientSent() {
        UUID reference = UUID.randomUUID();
        // 200: a boxed Long above 127 is another object, so == would call an identical repeat different.
        StockMovement first = adjustment(StockMovementType.RECEIVE, 200L, "MANUAL", reference, "batch", "kc-lan");

        assertTrue(first.sameAdjustmentAs(adjustment(StockMovementType.RECEIVE, 200L, "MANUAL", reference, "batch", "kc-minh")));
        assertFalse(first.sameAdjustmentAs(adjustment(StockMovementType.RETURN, 200L, "MANUAL", reference, "batch", "kc-lan")));
        assertFalse(first.sameAdjustmentAs(adjustment(StockMovementType.RECEIVE, 201L, "MANUAL", reference, "batch", "kc-lan")));
        assertFalse(first.sameAdjustmentAs(adjustment(StockMovementType.RECEIVE, 200L, null, reference, "batch", "kc-lan")));
        assertFalse(first.sameAdjustmentAs(adjustment(StockMovementType.RECEIVE, 200L, "MANUAL", null, "batch", "kc-lan")));
        assertFalse(first.sameAdjustmentAs(adjustment(StockMovementType.RECEIVE, 200L, "MANUAL", reference, null, "kc-lan")));

        StockMovement bare = adjustment(StockMovementType.RECEIVE, 1L, null, null, null, "kc-lan");
        assertTrue(bare.sameAdjustmentAs(adjustment(StockMovementType.RECEIVE, 1L, null, null, null, "kc-lan")));
        assertFalse(bare.sameAdjustmentAs(adjustment(StockMovementType.RECEIVE, 1L, null, null, "", "kc-lan")));
    }
}
