package com.dotran.oms.inventory.infrastructure.rest.api;

import com.dotran.oms.inventory.application.usecase.movement.GetStockMovementsUseCase;
import com.dotran.oms.inventory.infrastructure.rest.dto.response.StockMovementResponse;
import com.dotran.oms.inventory.infrastructure.rest.mapper.StockMovementRestMapper;
import com.dotran.oms.inventory.infrastructure.security.SecurityConfig;
import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "Stock Movement Management", description = "APIs for managing Stock Movement lifecycle")
@WebAdapter
@RestController
@RequestMapping(value = "/v1/inventory/inventories/stock-movements")
@RequiredArgsConstructor
@Slf4j
public class StockMovementController {

    private final GetStockMovementsUseCase getStockMovementsUseCase;
    private final StockMovementRestMapper stockMovementRestMapper;

    @SecurityRequirement(name = SecurityConfig.BEARER)
    @Operation(summary = "Get stock movements (old path)", deprecated = true, description = "Use GET "
            + "/v1/inventory/merchants/{merchantId}/stores/{storeId}/inventories/{inventoryId}/stock-movements. For a member "
            + "that holds the inventory's store; not paged. Removed once the Seller Centre has moved.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Stock movement retrieved successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = StockMovementResponse.class))),
            @ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such inventory in this store, or the caller may not act for the store", content = @Content)
    })
    @GetMapping("/{inventoryId}")
    @ResponseStatus(HttpStatus.OK)
    public List<StockMovementResponse> getStockMovements(@CurrentUser UserId actor, @PathVariable UUID inventoryId) {
        return stockMovementRestMapper.toStockMovementResponseList(getStockMovementsUseCase.getStockMovements(actor,
                InventoryId.of(inventoryId)));
    }
}
