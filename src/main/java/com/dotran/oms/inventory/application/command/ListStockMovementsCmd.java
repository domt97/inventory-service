package com.dotran.oms.inventory.application.command;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;

/** One page of an inventory's movements; {@code after} is null for the first page. */
public record ListStockMovementsCmd(UserId actor, MerchantId merchantId, StoreId storeId, InventoryId inventoryId,
                                    int pageSize, StockMovementCursor after) {

    public static final int MAX_PAGE_SIZE = 50;

    public ListStockMovementsCmd {
        if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
            throw new IllegalArgumentException("pageSize must be 1.." + MAX_PAGE_SIZE);
        }
    }
}
