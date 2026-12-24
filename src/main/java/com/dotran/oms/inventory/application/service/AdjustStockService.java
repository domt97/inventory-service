package com.dotran.oms.inventory.application.service;

import com.dotran.oms.inventory.application.command.AdjustStockCmd;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.mapper.InventoryMapper;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.repository.StockMovementRepository;
import com.dotran.oms.inventory.application.service.access.StockAccessGuard;
import com.dotran.oms.inventory.application.usecase.inventory.AdjustStockUseCase;
import com.dotran.oms.inventory.domain.exception.InsufficientStockException;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.domain.model.Inventory;
import com.dotran.oms.inventory.domain.model.StockMovement;
import com.dotran.oms.core.annotation.UseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

@UseCase
@RequiredArgsConstructor
@Slf4j
public class AdjustStockService implements AdjustStockUseCase {

    private final StockAccessGuard accessGuard;
    private final InventoryRepository repository;
    private final StockMovementRepository stockMovementRepository;
    private final InventoryMapper inventoryMapper;

    @Override
    @Transactional
    public InventoryDetailDto adjust(AdjustStockCmd cmd) {
        accessGuard.requireEditor(cmd.getActor(), cmd.getMerchantId(), cmd.getStoreId());

        // Scoped: the guard lets an OWNER pass for any store id, so this query is what keeps another merchant's row out.
        Inventory inventory = repository.getByIdAndMerchantAndStore(cmd.getInventoryId(), cmd.getMerchantId(), cmd.getStoreId())
                .orElseThrow(InventoryNotFoundException::new);

        inventory.adjust(cmd.getMovementType(), cmd.getQuantity()); // domain validation

        // Inventory.adjust already refused every type that is neither stock in nor stock out (the order holds).
        int updated;
        if (cmd.getMovementType().isStockIn()) {
            updated = repository.stockIn(cmd.getInventoryId(), cmd.getMerchantId(), cmd.getStoreId(), cmd.getQuantity());
        } else if (cmd.getMovementType().isStockOut()) {
            updated = repository.stockOut(cmd.getInventoryId(), cmd.getMerchantId(), cmd.getStoreId(), cmd.getQuantity());
        } else {
            throw new IllegalStateException("Not a manual movement type: " + cmd.getMovementType());
        }

        if (updated == 0) {
            throw new InsufficientStockException();
        }

        StockMovement savedStockMovement = stockMovementRepository.create(StockMovement.newInstance(
                inventory,
                cmd.getMovementType(),
                cmd.getQuantity(),
                cmd.getReferenceType(),
                cmd.getReferenceId(),
                cmd.getReason(),
                cmd.getActor()
        ));

        log.info("Inventory adjusted: id = {}, type: {}, quantity: {}",
                inventory.getId().getValue(), cmd.getMovementType(), cmd.getQuantity());
        log.info("Stock movement created: id = {}", savedStockMovement.getId().getValue());

        return inventoryMapper.toDetailDto(inventory);
    }
}
