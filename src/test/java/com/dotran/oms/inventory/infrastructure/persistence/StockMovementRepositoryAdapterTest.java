package com.dotran.oms.inventory.infrastructure.persistence;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import com.dotran.oms.inventory.common.id.StockMovementId;
import com.dotran.oms.inventory.common.id.StockReservationId;
import com.dotran.oms.inventory.domain.enums.ReservationStatus;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import com.dotran.oms.inventory.domain.model.StockMovement;
import com.dotran.oms.inventory.infrastructure.mapper.StockMovementPersistenceMapper;
import com.dotran.oms.inventory.infrastructure.persistence.entity.StockMovementEntity;
import com.dotran.oms.inventory.infrastructure.persistence.jpa.SpringDataStockMovementRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("StockMovementRepositoryAdapter")
class StockMovementRepositoryAdapterTest {

    @Mock
    private SpringDataStockMovementRepository repository;

    @Mock
    private StockMovementPersistenceMapper mapper;

    @InjectMocks
    private StockMovementRepositoryAdapter adapter;

    private UUID inventoryUUID;
    private InventoryId inventoryId;
    private MerchantId merchantId;
    private StoreId storeId;

    @BeforeEach
    void setUp() {
        inventoryUUID = UUID.randomUUID();
        inventoryId = InventoryId.of(inventoryUUID);
        merchantId = MerchantId.of(UUID.randomUUID());
        storeId = StoreId.of(UUID.randomUUID());
    }

    private StockMovement buildMovement() {
        return StockMovement.builder()
                .id(new StockMovementId(1L))
                .merchantId(merchantId)
                .storeId(storeId)
                .inventoryId(inventoryId)
                .type(StockMovementType.ADJUSTMENT_IN)
                .quantity(10L)
                .build();
    }

    private StockMovementEntity buildEntity(long id) {
        StockMovementEntity entity = new StockMovementEntity();
        entity.setId(id);
        return entity;
    }

    @Test
    @DisplayName("insertAdjustment: one row → true, a key that is taken → false; absent values are passed as null")
    void shouldInsertAdjustment() {
        UUID key = UUID.randomUUID();
        Instant at = Instant.parse("2026-12-24T08:00:00.123456Z");
        StockMovement movement = StockMovement.builder().merchantId(merchantId).storeId(storeId).inventoryId(inventoryId)
                .type(StockMovementType.ADJUSTMENT_IN).quantity(10L).idempotencyKey(key).createdAt(at).build();
        when(repository.insertAdjustment(merchantId.getValue(), storeId.getValue(), inventoryUUID, "ADJUSTMENT_IN", 10L, null,
                null, null, null, key, at)).thenReturn(1, 0);

        assertTrue(adapter.insertAdjustment(movement));
        assertFalse(adapter.insertAdjustment(movement));
    }

    @Nested
    @DisplayName("getByInventoryId")
    class GetByInventoryId {

        @Test
        @DisplayName("unwraps inventoryId UUID, queries, and returns mapped domain objects")
        void shouldReturnMovementsByInventoryId() {
            StockMovement movement = buildMovement();
            StockMovementEntity entity = buildEntity(1L);

            when(repository.findAllByInventoryId(inventoryUUID)).thenReturn(List.of(entity));
            when(mapper.fromEntity(entity)).thenReturn(movement);

            List<StockMovement> result = adapter.getByInventoryId(inventoryId);

            assertEquals(1, result.size());
            assertSame(movement, result.get(0));
            verify(repository).findAllByInventoryId(inventoryUUID);
        }

        @Test
        @DisplayName("returns empty list when no movements found")
        void shouldReturnEmptyWhenNoMovements() {
            when(repository.findAllByInventoryId(inventoryUUID)).thenReturn(List.of());

            List<StockMovement> result = adapter.getByInventoryId(inventoryId);

            assertTrue(result.isEmpty());
        }
    }

    @Test
    @DisplayName("page: the first page has its own query; a cursor passes its instant and id")
    void shouldPage() {
        StockMovement movement = buildMovement();
        StockMovementEntity entity = buildEntity(1L);
        Instant at = Instant.parse("2026-12-24T08:00:00.123456Z");
        when(mapper.fromEntity(entity)).thenReturn(movement);
        when(repository.findFirstPage(inventoryUUID, merchantId.getValue(), storeId.getValue(), 21)).thenReturn(List.of(entity));
        when(repository.findPageAfter(inventoryUUID, merchantId.getValue(), storeId.getValue(), at, 7L, 21))
                .thenReturn(List.of(entity, entity));

        assertEquals(1, adapter.page(inventoryId, merchantId, storeId, null, 21).size());
        assertEquals(2, adapter.page(inventoryId, merchantId, storeId, new StockMovementCursor(at, 7L), 21).size());
    }

    @Nested
    @DisplayName("insertForReservations")
    class InsertForReservations {

        @Test
        @DisplayName("passes distinct sorted ids, type and required status to the INSERT ... SELECT")
        void shouldDelegateWithSortedDistinctIds() {
            when(repository.insertForReservations(List.of(1L, 2L, 3L), "RESERVE", "ORDER_ITEM", "RESERVED", null)).thenReturn(3);

            int result = adapter.insertForReservations(
                    List.of(StockReservationId.of(3L), StockReservationId.of(1L), StockReservationId.of(2L),
                            StockReservationId.of(1L)),
                    StockMovementType.RESERVE, ReservationStatus.RESERVED, null);

            assertEquals(3, result);
        }

        @Test
        @DisplayName("returns 0 without a query for an empty list")
        void shouldSkipEmpty() {
            assertEquals(0, adapter.insertForReservations(List.of(), StockMovementType.SALE,
                    ReservationStatus.CONFIRMED, null));
            verifyNoInteractions(repository);
        }
    }
}
