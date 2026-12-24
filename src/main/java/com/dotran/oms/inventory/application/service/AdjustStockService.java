package com.dotran.oms.inventory.application.service;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.inventory.application.command.AdjustStockCmd;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.mapper.InventoryMapper;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.repository.StockMovementRepository;
import com.dotran.oms.inventory.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.inventory.application.service.access.StockAccessGuard;
import com.dotran.oms.inventory.application.usecase.inventory.AdjustStockUseCase;
import com.dotran.oms.inventory.domain.exception.IdempotencyKeyReusedException;
import com.dotran.oms.inventory.domain.exception.InsufficientStockException;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.domain.model.Inventory;
import com.dotran.oms.inventory.domain.model.StockMovement;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Objects;

/**
 * A manual stock adjustment, once per key (BR-INV-12). The movement is written <b>before</b> the stock changes, because it
 * carries the key: "take out 10 of 10", a lost answer and a repeat would otherwise meet the stock rule at 0 and be refused.
 * Any refusal rolls it back, so the key stays free. Of two requests with one key the second waits on the unique index until
 * the first has committed (a repeat) or rolled back (it applies itself).
 * <p>
 * It holds only its own index entry while it waits for the inventory row, and nothing that holds an inventory row writes a
 * key, so no cycle is possible.
 */
@UseCase
@RequiredArgsConstructor
@Slf4j
public class AdjustStockService implements AdjustStockUseCase {

    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(3);
    static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(5);

    private final TransactionTimeoutRepository timeouts;
    private final StockAccessGuard accessGuard;
    private final InventoryRepository repository;
    private final StockMovementRepository stockMovementRepository;
    private final InventoryMapper inventoryMapper;

    @Override
    @Transactional(timeout = 10)
    public InventoryDetailDto adjust(AdjustStockCmd cmd) {
        // A missing key is a wiring mistake: the movement would be written, but a repeat would count twice.
        Objects.requireNonNull(cmd.getIdempotencyKey(), "idempotencyKey");
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT); // reads no data
        accessGuard.requireEditor(cmd.getActor(), cmd.getMerchantId(), cmd.getStoreId());

        // Scoped: the guard lets an OWNER pass for any store id, so this query is what keeps another merchant's row out.
        Inventory inventory = repository.getByIdAndMerchantAndStore(cmd.getInventoryId(), cmd.getMerchantId(), cmd.getStoreId())
                .orElseThrow(InventoryNotFoundException::new);
        StockMovement movement = StockMovement.newInstance(
                inventory,
                cmd.getMovementType(),
                cmd.getQuantity(),
                cmd.getReferenceType(),
                cmd.getReferenceId(),
                cmd.getReason(),
                cmd.getActor(),
                cmd.getIdempotencyKey()
        );

        if (stockMovementRepository.insertAdjustment(movement)) {
            changeStock(cmd);
            log.info("Inventory adjusted: id = {}, type: {}, quantity: {}",
                    cmd.getInventoryId().getValue(), cmd.getMovementType(), cmd.getQuantity());
        } else {
            requireSameAdjustment(cmd, movement);
            log.info("Stock adjustment repeated, nothing changed: id = {}", cmd.getInventoryId().getValue());
        }

        return inventoryMapper.toDetailDto(current(cmd));
    }

    private void changeStock(AdjustStockCmd cmd) {
        // Read again: the insert may have waited for a request with the same key that then rolled back.
        current(cmd).adjust(cmd.getMovementType(), cmd.getQuantity()); // domain validation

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
    }

    private void requireSameAdjustment(AdjustStockCmd cmd, StockMovement movement) {
        // The conflicting row is committed (movements are never deleted), so a new statement sees it.
        StockMovement first = stockMovementRepository.getByIdempotencyKey(cmd.getInventoryId(), cmd.getMerchantId(),
                        cmd.getStoreId(), cmd.getIdempotencyKey())
                .orElseThrow(() -> new IllegalStateException("The movement of an idempotency key is missing"));
        if (!first.sameAdjustmentAs(movement)) {
            throw new IdempotencyKeyReusedException();
        }
    }

    private Inventory current(AdjustStockCmd cmd) {
        return repository.reload(cmd.getInventoryId(), cmd.getMerchantId(), cmd.getStoreId());
    }
}
