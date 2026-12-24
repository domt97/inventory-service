package com.dotran.oms.inventory.application.command;

import com.dotran.oms.inventory.domain.enums.StockMovementType;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.ReferenceId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.domain.id.MerchantId;
import jakarta.validation.constraints.Positive;
import lombok.Builder;
import lombok.Data;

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
}
