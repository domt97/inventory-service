package com.dotran.oms.inventory.domain.model;

import com.dotran.oms.core.domain.BaseDomain;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ReferenceId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.common.id.StockMovementId;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.experimental.SuperBuilder;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Getter
@SuperBuilder
@EqualsAndHashCode(callSuper = true)
public class StockMovement extends BaseDomain<StockMovementId> {

    /** Reference of every movement written for an order hold: the order line ({@code reference_id} = order item id). */
    public static final String REFERENCE_TYPE_ORDER_ITEM = "ORDER_ITEM";

    private MerchantId merchantId;
    private StoreId storeId;

    private InventoryId inventoryId;

    private StockMovementType type;

    private Long quantity;

    private String referenceType;
    private ReferenceId referenceId;

    private String reason;

    private Instant createdAt;
    /** Who made a manual adjustment (BR-USR-07, the IdP subject); null for an order's or the expiry's movement and old rows. */
    private UserId actorUserId;

    /** The client's key of a manual adjustment, which counts once per key (BR-INV-12); null for every other movement. */
    private UUID idempotencyKey;

    public static StockMovement newInstance(Inventory inventory, StockMovementType type, Long quantity,
                                            String referenceType, ReferenceId referenceId, String reason,
                                            UserId actorUserId, UUID idempotencyKey) {
        StockMovement stockMovement = StockMovement.builder()
                .merchantId(inventory.getMerchantId())
                .storeId(inventory.getStoreId())
                .inventoryId(inventory.getId())
                .type(type)
                .quantity(quantity)
                .referenceType(referenceType)
                .referenceId(referenceId)
                .reason(reason)
                .actorUserId(actorUserId)
                .idempotencyKey(idempotencyKey)
                .build();
        stockMovement.newStockMovement();

        return stockMovement;
    }

    /**
     * Whether both are the same adjustment, as the client sent it: what tells a repeat from a key used for something else.
     * Not the actor: the change was made once, and the stored movement names who made it.
     */
    public boolean sameAdjustmentAs(StockMovement other) {
        return Objects.equals(inventoryId, other.inventoryId)
                && type == other.type
                && Objects.equals(quantity, other.quantity)
                && Objects.equals(referenceType, other.referenceType)
                && Objects.equals(referenceId, other.referenceId)
                && Objects.equals(reason, other.reason);
    }

    public void newStockMovement() {
        this.createdAt = Instant.now();
    }
}
