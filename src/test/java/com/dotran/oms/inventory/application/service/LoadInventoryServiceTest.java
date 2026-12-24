package com.dotran.oms.inventory.application.service;

import org.mockito.InOrder;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.application.service.access.StockAccessGuard;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.mapper.InventoryMapper;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.domain.enums.InventoryStatus;
import com.dotran.oms.inventory.domain.model.Inventory;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.exception.NotFoundException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("LoadInventoryService")
class LoadInventoryServiceTest {

    private static final UserId ACTOR = UserId.of("kc-lan");

    @Mock
    private StockAccessGuard accessGuard;

    @Mock
    private InventoryRepository repository;

    @Mock
    private InventoryMapper mapper;

    @InjectMocks
    private LoadInventoryService loadInventoryService;

    private MerchantId merchantId;
    private StoreId storeId;
    private InventoryId inventoryId;
    private ProductId productId;

    @BeforeEach
    void setUp() {
        merchantId = MerchantId.of(UUID.randomUUID());
        storeId = StoreId.of(UUID.randomUUID());
        inventoryId = InventoryId.of(UUID.randomUUID());
        productId = ProductId.of(UUID.randomUUID());
    }

    private Inventory buildInventory(InventoryId id) {
        return Inventory.builder()
                .id(id)
                .merchantId(merchantId)
                .storeId(storeId)
                .productId(productId)
                .sku(SKU.of("SKU-001"))
                .quantity(100L)
                .reservedQuantity(0L)
                .status(InventoryStatus.ACTIVE)
                .build();
    }

    @Nested
    @DisplayName("loadInStore")
    class LoadInStore {

        @Test
        @DisplayName("checks access, then reads by id, merchant and store")
        void shouldReturnDtoWhenFound() {
            Inventory inventory = buildInventory(inventoryId);
            InventoryDetailDto dto = mock(InventoryDetailDto.class);
            when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(inventory));
            when(mapper.toDetailDto(inventory)).thenReturn(dto);

            assertSame(dto, loadInventoryService.loadInStore(ACTOR, merchantId, storeId, inventoryId));

            InOrder order = inOrder(accessGuard, repository);
            order.verify(accessGuard).requireReader(ACTOR, merchantId, storeId);
            order.verify(repository).getByIdAndMerchantAndStore(inventoryId, merchantId, storeId);
        }

        @Test
        @DisplayName("not in this store → 404")
        void shouldThrowWhenNotFound() {
            when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.empty());

            assertThrows(InventoryNotFoundException.class,
                    () -> loadInventoryService.loadInStore(ACTOR, merchantId, storeId, inventoryId));
        }

        @Test
        @DisplayName("refused → nothing read, on both seller reads")
        void shouldReadNothingWhenRefused() {
            doThrow(new InventoryNotFoundException()).when(accessGuard).requireReader(ACTOR, merchantId, storeId);

            assertThrows(InventoryNotFoundException.class,
                    () -> loadInventoryService.loadInStore(ACTOR, merchantId, storeId, inventoryId));
            assertThrows(InventoryNotFoundException.class,
                    () -> loadInventoryService.loadProductInStore(ACTOR, merchantId, storeId, productId));
            verifyNoInteractions(repository, mapper);
        }
    }

    @Nested
    @DisplayName("loadProductInStore")
    class LoadProductInStore {

        @Test
        @DisplayName("checks access, then maps the store's inventories; none → an empty list, not 404")
        void shouldReturnTheStoresInventories() {
            assertTrue(loadInventoryService.loadProductInStore(ACTOR, merchantId, storeId, productId).isEmpty());

            Inventory inventory = buildInventory(inventoryId);
            InventoryDetailDto dto = mock(InventoryDetailDto.class);
            when(repository.getByMerchantStoreAndProduct(merchantId, storeId, productId)).thenReturn(List.of(inventory));
            when(mapper.toDetailDto(inventory)).thenReturn(dto);
            assertEquals(List.of(dto), loadInventoryService.loadProductInStore(ACTOR, merchantId, storeId, productId));

            verify(accessGuard, times(2)).requireReader(ACTOR, merchantId, storeId);
        }
    }

    @Nested
    @DisplayName("loadByProductId")
    class LoadByProductId {

        @Test
        @DisplayName("returns mapped DTOs for all inventories matching product")
        void shouldReturnDtosWhenFound() {
            InventoryId id2 = InventoryId.of(UUID.randomUUID());
            Inventory inv1 = buildInventory(inventoryId);
            Inventory inv2 = buildInventory(id2);
            InventoryDetailDto dto1 = mock(InventoryDetailDto.class);
            InventoryDetailDto dto2 = mock(InventoryDetailDto.class);

            when(repository.getByProductId(productId)).thenReturn(List.of(inv1, inv2));
            when(mapper.toDetailDto(inv1)).thenReturn(dto1);
            when(mapper.toDetailDto(inv2)).thenReturn(dto2);

            List<InventoryDetailDto> result = loadInventoryService.loadByProductId(productId);

            assertEquals(2, result.size());
            verify(mapper, times(2)).toDetailDto(any());
            verifyNoInteractions(accessGuard); // the storefront's anonymous read
        }

        @Test
        @DisplayName("throws NotFoundException when no inventories found for product")
        void shouldThrowWhenNoneFound() {
            when(repository.getByProductId(productId)).thenReturn(Collections.emptyList());

            assertThrows(NotFoundException.class,
                    () -> loadInventoryService.loadByProductId(productId));
            verifyNoInteractions(mapper);
        }
    }
}
