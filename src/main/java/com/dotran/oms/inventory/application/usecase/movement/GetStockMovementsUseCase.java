package com.dotran.oms.inventory.application.usecase.movement;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.application.command.ListStockMovementsCmd;
import com.dotran.oms.inventory.application.dto.StockMovementDto;
import com.dotran.oms.inventory.application.dto.StockMovementPage;

import java.util.List;

public interface GetStockMovementsUseCase {

    /** One page of the inventory's movements, newest first, for a member that holds the store. */
    StockMovementPage page(ListStockMovementsCmd cmd);

    /** Every movement of the inventory (the old path, open question 52); the store to check is the inventory's own. */
    List<StockMovementDto> getStockMovements(UserId actor, InventoryId inventoryId);
}
