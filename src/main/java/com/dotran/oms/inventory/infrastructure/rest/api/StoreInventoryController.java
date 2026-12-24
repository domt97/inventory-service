package com.dotran.oms.inventory.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.inventory.application.command.ListStockMovementsCmd;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import com.dotran.oms.inventory.application.dto.StockMovementPage;
import com.dotran.oms.inventory.application.usecase.inventory.AdjustStockUseCase;
import com.dotran.oms.inventory.application.usecase.inventory.LoadInventoryUseCase;
import com.dotran.oms.inventory.application.usecase.movement.GetStockMovementsUseCase;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.StockAdjustmentRequest;
import com.dotran.oms.inventory.infrastructure.rest.dto.response.InventoryDetailResponse;
import com.dotran.oms.inventory.infrastructure.rest.dto.response.StockMovementPageResponse;
import com.dotran.oms.inventory.infrastructure.rest.mapper.InventoryRestMapper;
import com.dotran.oms.inventory.infrastructure.rest.mapper.StockMovementCursorCodec;
import com.dotran.oms.inventory.infrastructure.rest.mapper.StockMovementRestMapper;
import com.dotran.oms.inventory.infrastructure.security.SecurityConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * A store's stock for its merchant's members (ADR 0008, BR-USR-06). Every call needs a user token (SecurityConfig, 401)
 * and a membership that covers the store ({@code StockAccessGuard}, 404); adjusting needs the OWNER or a MANAGER (403).
 * Query parameters are read as text and checked here, so a bad one is a 400 that never repeats the input.
 */
@SecurityRequirement(name = SecurityConfig.BEARER)
@Tag(name = "Store stock", description = "A store's stock and its movements, for the merchant's members")
@WebAdapter
@RestController
@RequestMapping("/v1/inventory/merchants/{merchantId}/stores/{storeId}")
@RequiredArgsConstructor
public class StoreInventoryController {

    static final int DEFAULT_PAGE_SIZE = 20;
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";

    private final LoadInventoryUseCase loadInventory;
    private final AdjustStockUseCase adjustStock;
    private final GetStockMovementsUseCase stockMovements;
    private final InventoryRestMapper inventoryMapper;
    private final StockMovementRestMapper movementMapper;

    @Operation(summary = "One inventory of the store")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The inventory"),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such inventory in this store, or the caller may not act for the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "AUTH_UNAVAILABLE: the identity provider's keys cannot be loaded", content = @Content)})
    @GetMapping("/inventories/{inventoryId}")
    public InventoryDetailResponse get(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                       @PathVariable UUID storeId, @PathVariable UUID inventoryId) {
        return inventoryMapper.toInventoryDetailResponse(loadInventory.loadInStore(actor, MerchantId.of(merchantId),
                StoreId.of(storeId), InventoryId.of(inventoryId)));
    }

    @Operation(summary = "A product's inventories in the store", description = "One per SKU, by SKU; an empty list when "
            + "the product has none here.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The inventories, possibly none"),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "404", description = "The caller may not act for the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "AUTH_UNAVAILABLE: the identity provider's keys cannot be loaded", content = @Content)})
    @GetMapping("/products/{productId}/inventories")
    public List<InventoryDetailResponse> byProduct(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                                   @PathVariable UUID storeId, @PathVariable UUID productId) {
        return inventoryMapper.toInventoryDetailResponseList(loadInventory.loadProductInStore(actor,
                MerchantId.of(merchantId), StoreId.of(storeId), ProductId.of(productId)));
    }

    @Operation(summary = "The inventory's stock movements", description = "Newest first.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "One page"),
            @ApiResponse(responseCode = "400", description = "pageSize not 1..50, or a cursor this list did not return", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such inventory in this store, or the caller may not act for the store", content = @Content),
            @ApiResponse(responseCode = "503", description = "AUTH_UNAVAILABLE: the identity provider's keys cannot be loaded", content = @Content)})
    @GetMapping("/inventories/{inventoryId}/stock-movements")
    public StockMovementPageResponse movements(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                               @PathVariable UUID storeId, @PathVariable UUID inventoryId,
                                               @Parameter(description = "1..50, default 20")
                                               @RequestParam(required = false) String pageSize,
                                               @Parameter(description = "nextCursor of the previous page")
                                               @RequestParam(required = false) String after) {
        StockMovementCursor cursor = after == null ? null : StockMovementCursorCodec.decode(after)
                .orElseThrow(() -> new ValidationException("after is not a cursor of this list"));
        StockMovementPage page = stockMovements.page(new ListStockMovementsCmd(actor, MerchantId.of(merchantId),
                StoreId.of(storeId), InventoryId.of(inventoryId), pageSize(pageSize), cursor));
        return new StockMovementPageResponse(movementMapper.toStockMovementResponseList(page.items()),
                StockMovementCursorCodec.encode(page.next()));
    }

    @Operation(summary = "Adjust the stock by hand", description = "OWNER, or a MANAGER of the store. Adds or removes "
            + "whole units of on-hand stock and records who did it. Counts once per Idempotency-Key: the same key and content "
            + "again changes nothing and answers the current stock. Take a new key only after a 200 or a 409 "
            + "IDEMPOTENCY_KEY_REUSED; after no answer or any other one keep it, also when the content changes, because an "
            + "earlier request may still have been applied.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Adjusted"),
            @ApiResponse(responseCode = "400", description = "Missing or invalid Idempotency-Key, invalid body, or a movement type kept for orders (RESERVE, RESERVE_RELEASE, RESERVE_EXPIRE)", content = @Content),
            @ApiResponse(responseCode = "401", description = "No or invalid token (code UNAUTHENTICATED)", content = @Content),
            @ApiResponse(responseCode = "403", description = "STAFF may not adjust (code FORBIDDEN)", content = @Content),
            @ApiResponse(responseCode = "404", description = "No such inventory in this store, or the caller may not act for the store", content = @Content),
            @ApiResponse(responseCode = "409", description = "INSUFFICIENT_STOCK: not enough available stock; the key stays free. "
                    + "IDEMPOTENCY_KEY_REUSED: the key already made another adjustment, which was applied", content = @Content),
            @ApiResponse(responseCode = "503", description = "STOCK_BUSY: try again with the same key (Retry-After); AUTH_UNAVAILABLE: the identity provider's keys cannot be loaded", content = @Content)})
    @PostMapping("/inventories/{inventoryId}/stock-adjustments")
    public InventoryDetailResponse adjust(@CurrentUser UserId actor, @PathVariable UUID merchantId,
                                          @PathVariable UUID storeId, @PathVariable UUID inventoryId,
                                          @Parameter(description = "A UUID chosen by the client", required = true)
                                          @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
                                          @Valid @RequestBody StockAdjustmentRequest request) {
        return inventoryMapper.toInventoryDetailResponse(adjustStock.adjust(inventoryMapper.toAdjustStockCmd(actor,
                merchantId, storeId, inventoryId, idempotencyKey(idempotencyKey), request)));
    }

    private static UUID idempotencyKey(String value) {
        // isUuid first: UUID.fromString also takes short forms such as 1-1-1-1-1. Two headers arrive joined by a comma.
        if (!LogSanitizer.isUuid(value)) {
            throw new ValidationException(IDEMPOTENCY_KEY + " must be one UUID");
        }
        return UUID.fromString(value);
    }

    private static int pageSize(String value) {
        if (value == null) {
            return DEFAULT_PAGE_SIZE;
        }
        try {
            int size = Integer.parseInt(value);
            if (size >= 1 && size <= ListStockMovementsCmd.MAX_PAGE_SIZE) {
                return size;
            }
        } catch (NumberFormatException e) {
            // answered below
        }
        throw new ValidationException("pageSize must be a number from 1 to " + ListStockMovementsCmd.MAX_PAGE_SIZE);
    }
}
