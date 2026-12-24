package com.dotran.oms.inventory.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.inventory.application.usecase.inventory.LoadInventoryUseCase;
import com.dotran.oms.inventory.infrastructure.rest.dto.response.InventoryDetailResponse;
import com.dotran.oms.inventory.infrastructure.rest.mapper.InventoryRestMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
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

@Tag(name = "Inventory Management", description = "APIs for managing inventory lifecycle")
@WebAdapter
@RestController
@RequestMapping(value = "/v1/inventory/inventories")
@RequiredArgsConstructor
@Slf4j
public class InventoryController {

    private final LoadInventoryUseCase loadInventoryUseCase;
    private final InventoryRestMapper restMapper;

    @Operation(summary = "A product's availability (storefront)", description = "Anonymous (BR-USR-05): no access check.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Inventory retrieved successfully",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = InventoryDetailResponse.class))),
            @ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
            @ApiResponse(responseCode = "404", description = "Inventory not found", content = @Content)
    })
    @GetMapping("/products/{productId}")
    @ResponseStatus(HttpStatus.OK)
    public List<InventoryDetailResponse> getAllProductInventory(@PathVariable UUID productId) {
        return restMapper.toInventoryDetailResponseList(loadInventoryUseCase.loadByProductId(ProductId.of(productId)));
    }
}
