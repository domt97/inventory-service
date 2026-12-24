package com.dotran.oms.inventory.infrastructure.rest.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record StockMovementPageResponse(
        List<StockMovementResponse> items,
        @Schema(description = "Opaque; pass as `after` for the next page. Null on the last page") String nextCursor) {
}
