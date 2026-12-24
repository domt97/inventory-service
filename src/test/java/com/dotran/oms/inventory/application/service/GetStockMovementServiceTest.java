package com.dotran.oms.inventory.application.service;

import java.time.Instant;
import com.dotran.oms.inventory.application.dto.StockMovementPage;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import com.dotran.oms.inventory.application.command.ListStockMovementsCmd;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.application.service.access.StockAccessGuard;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.application.dto.StockMovementDto;
import com.dotran.oms.inventory.application.mapper.StockMovementMapper;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.repository.StockMovementRepository;
import com.dotran.oms.inventory.common.id.StockMovementId;
import com.dotran.oms.inventory.domain.enums.InventoryStatus;
import com.dotran.oms.inventory.domain.model.Inventory;
import com.dotran.oms.inventory.domain.model.StockMovement;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.MerchantId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("GetStockMovementService")
class GetStockMovementServiceTest {

    private static final UserId ACTOR = UserId.of("kc-lan");

    @Mock
    private StockAccessGuard accessGuard;

    @Mock
    private StockMovementRepository stockMovementRepository;

    @Mock
    private InventoryRepository inventoryRepository;

    @Mock
    private StockMovementMapper stockMovementMapper;

    @InjectMocks
    private GetStockMovementService getStockMovementService;

    private MerchantId merchantId;
    private StoreId storeId;
    private InventoryId inventoryId;

    @BeforeEach
    void setUp() {
        merchantId = MerchantId.of(UUID.randomUUID());
        storeId = StoreId.of(UUID.randomUUID());
        inventoryId = InventoryId.of(UUID.randomUUID());
    }

    private Inventory buildInventory() {
        return Inventory.builder()
                .id(inventoryId)
                .merchantId(merchantId)
                .storeId(storeId)
                .productId(ProductId.of(UUID.randomUUID()))
                .sku(SKU.of("SKU-001"))
                .quantity(100L)
                .reservedQuantity(0L)
                .status(InventoryStatus.ACTIVE)
                .build();
    }

    private ListStockMovementsCmd pageOf(int size) {
        return new ListStockMovementsCmd(ACTOR, merchantId, storeId, inventoryId, size, null);
    }

    private StockMovement at(long id, Instant createdAt) {
        return StockMovement.builder().id(new StockMovementId(id)).createdAt(createdAt).build();
    }

    @Test
    @DisplayName("page: one row more than asked decides the cursor, which is the last row returned; the last page has none")
    void pageCursor() {
        Instant t = Instant.parse("2026-12-24T08:00:00.123456Z");
        when(inventoryRepository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId))
                .thenReturn(Optional.of(buildInventory()));
        when(stockMovementRepository.page(inventoryId, merchantId, storeId, null, 3))
                .thenReturn(List.of(at(9, t), at(4, t.minusSeconds(1)), at(7, t.minusSeconds(2))))
                .thenReturn(List.of(at(9, t), at(4, t.minusSeconds(1))));
        when(stockMovementMapper.toStockMovementDto(any())).thenReturn(mock(StockMovementDto.class));

        StockMovementPage first = getStockMovementService.page(pageOf(2));
        assertEquals(2, first.items().size());
        assertEquals(new StockMovementCursor(t.minusSeconds(1), 4), first.next());

        StockMovementPage last = getStockMovementService.page(pageOf(2));
        assertEquals(2, last.items().size());
        assertNull(last.next());
    }

    @Test
    @DisplayName("page: an inventory without movements is an empty page without a cursor")
    void emptyPage() {
        when(inventoryRepository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId))
                .thenReturn(Optional.of(buildInventory()));
        when(stockMovementRepository.page(inventoryId, merchantId, storeId, null, 21)).thenReturn(List.of());

        StockMovementPage page = getStockMovementService.page(pageOf(20));

        assertTrue(page.items().isEmpty());
        assertNull(page.next());
    }

    @Test
    @DisplayName("page: refused → nothing read; not in this store → 404 and no movement read")
    void pageRefusals() {
        when(inventoryRepository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.empty());
        assertThrows(InventoryNotFoundException.class, () -> getStockMovementService.page(pageOf(20)));
        verify(accessGuard).requireReader(ACTOR, merchantId, storeId);
        verifyNoInteractions(stockMovementRepository);

        reset(inventoryRepository);
        doThrow(new InventoryNotFoundException()).when(accessGuard).requireReader(ACTOR, merchantId, storeId);
        assertThrows(InventoryNotFoundException.class, () -> getStockMovementService.page(pageOf(20)));
        verifyNoInteractions(inventoryRepository, stockMovementRepository);
    }
}
