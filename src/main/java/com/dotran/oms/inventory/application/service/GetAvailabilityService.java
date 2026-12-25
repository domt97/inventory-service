package com.dotran.oms.inventory.application.service;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.inventory.application.command.GetAvailabilityCmd;
import com.dotran.oms.inventory.application.config.AvailabilityProperties;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityDto;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityRow;
import com.dotran.oms.inventory.application.dto.availability.StockKey;
import com.dotran.oms.inventory.application.metrics.AvailabilityMetrics;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.usecase.inventory.GetAvailabilityUseCase;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What of a cart can be bought now, for cart-service (ADR 0011): one query whatever the size of the cart. Read-only,
 * without a row lock, and indicative (BR-CRT-03): the reserve decides.
 *
 * <p>Not {@code @Transactional}: a permit ({@link AvailabilityProperties}) is taken <b>before</b> the transaction, and so
 * before a database connection. That is what keeps a flood of cart pages away from the stock commands' connections.
 */
@UseCase
public class GetAvailabilityService implements GetAvailabilityUseCase {

    /** Bounds the query once the read has its connection; the caller gives up after 1.5 s. */
    static final int TIMEOUT_SECONDS = 2;

    private final InventoryRepository inventoryRepository;
    private final AvailabilityMetrics metrics;
    private final TransactionTemplate readOnly;
    private final Semaphore permits;
    private final long permitWaitMillis;

    public GetAvailabilityService(InventoryRepository inventoryRepository, AvailabilityMetrics metrics,
                                  PlatformTransactionManager transactionManager, AvailabilityProperties properties) {
        this.inventoryRepository = inventoryRepository;
        this.metrics = metrics;
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.readOnly.setTimeout(TIMEOUT_SECONDS);
        // Fair: a waiting read is not overtaken until its wait is over.
        this.permits = new Semaphore(properties.getPermits(), true);
        this.permitWaitMillis = properties.getPermitWait().toMillis();
    }

    @Override
    public AvailabilityDto get(GetAvailabilityCmd cmd) {
        List<StockKey> keys = keys(cmd);
        // Nothing that can exist was asked for: no permit, no connection.
        return answer(cmd, keys.isEmpty() ? List.of() : read(keys));
    }

    private List<AvailabilityRow> read(List<StockKey> keys) {
        takePermit();
        try {
            return readOnly.execute(status -> inventoryRepository.findAvailability(keys));
        } finally {
            permits.release();
        }
    }

    private void takePermit() {
        try {
            if (permits.tryAcquire(permitWaitMillis, TimeUnit.MILLISECONDS)) {
                return;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        metrics.refused();
        throw new AvailabilityBusyException();
    }

    private static List<StockKey> keys(GetAvailabilityCmd cmd) {
        return cmd.stores().stream()
                .flatMap(s -> s.skus().stream().distinct().filter(GetAvailabilityService::canExist)
                        .map(code -> new StockKey(s.merchantId(), s.storeId(), SKU.of(code))))
                .toList();
    }

    /** A null, blank, too long or NUL-containing code cannot be in the column (the same rule as stores-service's cart-items). */
    private static boolean canExist(String code) {
        return code != null && !code.isBlank() && code.length() <= StockCommandValidation.MAX_SKU_LENGTH
                && code.indexOf('\u0000') < 0;
    }

    private static AvailabilityDto answer(GetAvailabilityCmd cmd, List<AvailabilityRow> found) {
        // First one wins: an unpaired surrogate reaches Postgres as '?', so the row of the code '?' can come back twice.
        Map<UUID, Map<String, AvailabilityRow>> rows = found.stream().collect(Collectors.groupingBy(AvailabilityRow::storeId,
                Collectors.toMap(AvailabilityRow::sku, Function.identity(), (a, b) -> a)));
        return new AvailabilityDto(cmd.stores().stream().map(store -> {
            UUID storeId = store.storeId().getValue();
            // not Map.of(): it throws on a null code
            Map<String, AvailabilityRow> own = rows.getOrDefault(storeId, Collections.emptyMap());
            return new AvailabilityDto.StoreItems(store.merchantId().getValue(), storeId, store.skus().stream().distinct()
                    .map(code -> own.containsKey(code) ? AvailabilityDto.Item.of(own.get(code))
                            : AvailabilityDto.Item.notFound(code))
                    .toList());
        }).toList());
    }
}
