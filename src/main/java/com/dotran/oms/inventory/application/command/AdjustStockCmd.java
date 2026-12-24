package com.dotran.oms.inventory.application.command;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ReferenceId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import jakarta.validation.constraints.Positive;
import lombok.Builder;
import lombok.Data;

import java.util.UUID;

@Data
@Builder
public class AdjustStockCmd {

    /** Who adjusts (BR-USR-07); StockAccessGuard refuses a command without it. */
    private UserId actor;

    private MerchantId merchantId;
    private StoreId storeId;
    private InventoryId inventoryId;
    @Positive
    private Long quantity;
    private StockMovementType movementType;
    private String referenceType;
    private ReferenceId referenceId;
    private String reason;

    /** Makes a repeat count once (BR-INV-12); null on the old path only, which has no protection. */
    private UUID idempotencyKey;
}
