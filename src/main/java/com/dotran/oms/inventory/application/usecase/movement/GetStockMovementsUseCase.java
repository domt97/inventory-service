package com.dotran.oms.inventory.application.usecase.movement;

import com.dotran.oms.inventory.application.command.ListStockMovementsCmd;
import com.dotran.oms.inventory.application.dto.StockMovementPage;

public interface GetStockMovementsUseCase {

    /** One page of the inventory's movements, newest first, for a member that holds the store. */
    StockMovementPage page(ListStockMovementsCmd cmd);
}
