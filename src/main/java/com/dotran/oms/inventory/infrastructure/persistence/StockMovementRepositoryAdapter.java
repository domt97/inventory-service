package com.dotran.oms.inventory.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import com.dotran.oms.inventory.application.repository.StockMovementRepository;
import com.dotran.oms.inventory.common.id.StockReservationId;
import com.dotran.oms.inventory.domain.enums.ReservationStatus;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import com.dotran.oms.inventory.domain.model.StockMovement;
import com.dotran.oms.inventory.infrastructure.mapper.StockMovementPersistenceMapper;
import com.dotran.oms.inventory.infrastructure.persistence.entity.StockMovementEntity;
import com.dotran.oms.inventory.infrastructure.persistence.jpa.SpringDataStockMovementRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@PersistenceAdapter
@RequiredArgsConstructor
public class StockMovementRepositoryAdapter implements StockMovementRepository {

    private final SpringDataStockMovementRepository repository;
    private final StockMovementPersistenceMapper mapper;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean insertAdjustment(StockMovement movement) {
        return repository.insertAdjustment(movement.getMerchantId().getValue(), movement.getStoreId().getValue(),
                movement.getInventoryId().getValue(), movement.getType().name(), movement.getQuantity(),
                movement.getReferenceType(),
                movement.getReferenceId() == null ? null : movement.getReferenceId().getValue(), movement.getReason(),
                movement.getActorUserId() == null ? null : movement.getActorUserId().getValue(),
                movement.getIdempotencyKey(), movement.getCreatedAt()) == 1;
    }

    @Override
    public Optional<StockMovement> getByIdempotencyKey(InventoryId inventoryId, MerchantId merchantId, StoreId storeId,
                                                       UUID key) {
        return repository.findByInventoryIdAndMerchantIdAndStoreIdAndIdempotencyKey(inventoryId.getValue(),
                merchantId.getValue(), storeId.getValue(), key).map(mapper::fromEntity);
    }

    @Override
    public List<StockMovement> getByInventoryId(InventoryId inventoryId) {
        return repository.findAllByInventoryId(inventoryId.getValue())
                .stream()
                .map(mapper::fromEntity)
                .toList();
    }

    @Override
    public List<StockMovement> page(InventoryId inventoryId, MerchantId merchantId, StoreId storeId,
                                    StockMovementCursor after, int limit) {
        List<StockMovementEntity> rows = after == null
                ? repository.findFirstPage(inventoryId.getValue(), merchantId.getValue(), storeId.getValue(), limit)
                : repository.findPageAfter(inventoryId.getValue(), merchantId.getValue(), storeId.getValue(),
                        after.createdAt(), after.id(), limit);
        return rows.stream().map(mapper::fromEntity).toList();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int insertForReservations(Collection<StockReservationId> reservationIds, StockMovementType type,
                                     ReservationStatus requiredStatus, String reason) {
        if (reservationIds.isEmpty()) {
            return 0;
        }
        return repository.insertForReservations(
                reservationIds.stream().map(StockReservationId::getValue).distinct().sorted().toList(),
                type.name(), StockMovement.REFERENCE_TYPE_ORDER_ITEM, requiredStatus.name(), reason);
    }
}
