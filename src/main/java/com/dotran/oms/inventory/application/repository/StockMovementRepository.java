package com.dotran.oms.inventory.application.repository;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import com.dotran.oms.inventory.common.id.StockReservationId;
import com.dotran.oms.inventory.domain.enums.ReservationStatus;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import com.dotran.oms.inventory.domain.model.StockMovement;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface StockMovementRepository {

    /**
     * Writes a manual adjustment's movement, unless its key already made one for this inventory: then false, nothing written.
     * Waits while another transaction is writing the same key. A movement without a key is always written.
     */
    boolean insertAdjustment(StockMovement movement);

    /** The movement a key made in the merchant's and store's inventory. */
    Optional<StockMovement> getByIdempotencyKey(InventoryId inventoryId, MerchantId merchantId, StoreId storeId, UUID key);

    List<StockMovement> getByInventoryId(InventoryId inventoryId);

    /** At most {@code limit} movements of the merchant's and store's inventory, newest first, after the cursor when given. */
    List<StockMovement> page(InventoryId inventoryId, MerchantId merchantId, StoreId storeId, StockMovementCursor after,
                             int limit);

    /**
     * One movement of {@code type} per reservation that is now in {@code requiredStatus}: quantity of the reservation,
     * reference {@code ORDER_ITEM} / order item id, {@code reservation_id} set (BR-INV-05). Set-based
     * {@code INSERT ... SELECT ... ON CONFLICT (reservation_id, type) DO NOTHING}. Empty input → 0, no query.
     *
     * @return rows inserted
     */
    int insertForReservations(Collection<StockReservationId> reservationIds, StockMovementType type,
                              ReservationStatus requiredStatus, String reason);
}
