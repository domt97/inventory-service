package com.dotran.oms.inventory.application.service;

import com.dotran.oms.inventory.application.command.ListStockMovementsCmd;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import com.dotran.oms.inventory.application.dto.StockMovementDto;
import com.dotran.oms.inventory.application.dto.StockMovementPage;
import com.dotran.oms.inventory.application.mapper.StockMovementMapper;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.repository.StockMovementRepository;
import com.dotran.oms.inventory.application.service.access.StockAccessGuard;
import com.dotran.oms.inventory.application.usecase.movement.GetStockMovementsUseCase;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.domain.model.Inventory;
import com.dotran.oms.inventory.domain.model.StockMovement;
import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.UserId;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@UseCase
@RequiredArgsConstructor
public class GetStockMovementService implements GetStockMovementsUseCase {

    private final StockAccessGuard accessGuard;
    private final StockMovementRepository stockMovementRepository;
    private final InventoryRepository inventoryRepository;
    private final StockMovementMapper stockMovementMapper;

    @Override
    @Transactional(readOnly = true)
    public StockMovementPage page(ListStockMovementsCmd cmd) {
        accessGuard.requireReader(cmd.actor(), cmd.merchantId(), cmd.storeId());
        inventoryRepository.getByIdAndMerchantAndStore(cmd.inventoryId(), cmd.merchantId(), cmd.storeId())
                .orElseThrow(InventoryNotFoundException::new);

        List<StockMovement> rows = stockMovementRepository.page(cmd.inventoryId(), cmd.merchantId(), cmd.storeId(),
                cmd.after(), cmd.pageSize() + 1);
        boolean more = rows.size() > cmd.pageSize();
        List<StockMovement> items = more ? rows.subList(0, cmd.pageSize()) : rows;
        StockMovement last = more ? items.get(items.size() - 1) : null;
        return new StockMovementPage(items.stream().map(stockMovementMapper::toStockMovementDto).toList(),
                last == null ? null : new StockMovementCursor(last.getCreatedAt(), last.getId().getValue()));
    }

    /** The one use case that reads before the guard: only the row knows its merchant and store. Refused = not found. */
    @Override
    @Transactional(readOnly = true)
    public List<StockMovementDto> getStockMovements(UserId actor, InventoryId inventoryId) {
        Inventory inventory = inventoryRepository.getById(inventoryId).orElseThrow(InventoryNotFoundException::new);
        accessGuard.requireReader(actor, inventory.getMerchantId(), inventory.getStoreId());

        return stockMovementRepository.getByInventoryId(inventory.getId()).stream()
                .map(stockMovementMapper::toStockMovementDto)
                .toList();
    }
}
