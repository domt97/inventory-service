package com.dotran.oms.inventory.application.dto;

import java.util.List;

/** One page of an inventory's movements, newest first; {@code next} is null on the last page. */
public record StockMovementPage(List<StockMovementDto> items, StockMovementCursor next) {
}
