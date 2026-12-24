package com.dotran.oms.inventory.application.service;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.inventory.application.command.AdjustStockCmd;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.mapper.InventoryMapper;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.repository.StockMovementRepository;
import com.dotran.oms.inventory.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.inventory.application.service.access.StockAccessGuard;
import com.dotran.oms.inventory.domain.enums.InventoryStatus;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import com.dotran.oms.inventory.domain.exception.IdempotencyKeyReusedException;
import com.dotran.oms.inventory.domain.exception.InsufficientStockException;
import com.dotran.oms.inventory.domain.exception.InvalidMovementTypeException;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.domain.model.Inventory;
import com.dotran.oms.inventory.domain.model.StockMovement;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AdjustStockService")
class AdjustStockServiceTest {

    private static final UserId ACTOR = UserId.of("kc-lan");

    @Mock
    private TransactionTimeoutRepository timeouts;

    @Mock
    private StockAccessGuard accessGuard;

    @Mock
    private InventoryRepository repository;

    @Mock
    private StockMovementRepository stockMovementRepository;

    @Mock
    private InventoryMapper inventoryMapper;

    @InjectMocks
    private AdjustStockService adjustStockService;

    private MerchantId merchantId;
    private StoreId storeId;
    private InventoryId inventoryId;

    @BeforeEach
    void setUp() {
        merchantId = MerchantId.of(UUID.randomUUID());
        storeId = StoreId.of(UUID.randomUUID());
        inventoryId = InventoryId.of(UUID.randomUUID());
    }

    private Inventory buildInventory(long quantity, long reservedQuantity) {
        return Inventory.builder()
                .id(inventoryId)
                .merchantId(merchantId)
                .storeId(storeId)
                .productId(ProductId.of(UUID.randomUUID()))
                .sku(SKU.of("SKU-001"))
                .quantity(quantity)
                .reservedQuantity(reservedQuantity)
                .status(InventoryStatus.ACTIVE)
                .build();
    }

    /** The key is new: the movement is written, and the stock is read again before it changes. */
    private void applied() {
        when(stockMovementRepository.insertAdjustment(any(StockMovement.class))).thenReturn(true);
        reloads(buildInventory(100L, 0L));
    }

    private void reloads(Inventory inventory) {
        when(repository.reload(inventoryId, merchantId, storeId)).thenReturn(inventory);
    }

    private AdjustStockCmd buildCmd(StockMovementType type, long quantity) {
        return AdjustStockCmd.builder()
                .actor(ACTOR)
                .merchantId(merchantId)
                .storeId(storeId)
                .inventoryId(inventoryId)
                .movementType(type)
                .quantity(quantity)
                .reason("Test adjustment")
                .idempotencyKey(UUID.randomUUID())
                .build();
    }

    @Test
    @DisplayName("STOCK_IN calls stockIn repository and returns updated inventory")
    void shouldCallStockInForStockInType() {
        Inventory inventory = buildInventory(100L, 20L);
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_IN, 50L);

        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(inventory));
        when(repository.stockIn(inventoryId, merchantId, storeId, 50L)).thenReturn(1);
        applied();
        when(inventoryMapper.toDetailDto(any())).thenReturn(mock(InventoryDetailDto.class));

        adjustStockService.adjust(cmd);

        verify(repository).stockIn(inventoryId, merchantId, storeId, 50L);
        verify(repository, never()).stockOut(any(), any(), any(), anyLong());
    }

    @Test
    @DisplayName("STOCK_OUT calls stockOut repository when sufficient available stock")
    void shouldCallStockOutForStockOutType() {
        Inventory inventory = buildInventory(100L, 20L); // available = 80
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_OUT, 50L);

        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(inventory));
        when(repository.stockOut(inventoryId, merchantId, storeId, 50L)).thenReturn(1);
        applied();
        when(inventoryMapper.toDetailDto(any())).thenReturn(mock(InventoryDetailDto.class));

        adjustStockService.adjust(cmd);

        verify(repository).stockOut(inventoryId, merchantId, storeId, 50L);
        verify(repository, never()).stockIn(any(), any(), any(), anyLong());
    }

    @Test
    @DisplayName("throws NotFoundException when inventory does not exist")
    void shouldThrowWhenInventoryNotFound() {
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_IN, 10L);

        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class, () -> adjustStockService.adjust(cmd));
    }

    @Test
    @DisplayName("throws InsufficientStockException when STOCK_OUT atomic SQL guard fails")
    void shouldThrowWhenStockOutGuardFails() {
        Inventory inventory = buildInventory(100L, 90L); // available = 10
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_OUT, 50L);

        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(inventory));
        applied();
        reloads(inventory);

        assertThrows(InsufficientStockException.class, () -> adjustStockService.adjust(cmd));
        verify(repository, never()).stockOut(any(), any(), any(), anyLong());
    }

    @Test
    @DisplayName("a command without a key is a wiring mistake: refused before anything is read or written (BR-INV-12)")
    void shouldRefuseACommandWithoutAKey() {
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_IN, 50L);
        cmd.setIdempotencyKey(null);

        assertThrows(NullPointerException.class, () -> adjustStockService.adjust(cmd));

        verifyNoInteractions(timeouts, accessGuard, repository, stockMovementRepository, inventoryMapper);
    }

    @Test
    @DisplayName("the movement with the key is written first, then the stock changes, then the row is read for the answer")
    void shouldWriteTheMovementFirst() {
        UUID key = UUID.randomUUID();
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_IN, 50L);
        cmd.setIdempotencyKey(key);
        Inventory before = buildInventory(100L, 0L);
        Inventory after = buildInventory(157L, 0L); // another change came in between: the answer is the row, not 100 + 50
        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(before));
        when(stockMovementRepository.insertAdjustment(any())).thenReturn(true);
        when(repository.reload(inventoryId, merchantId, storeId)).thenReturn(before, after);
        when(repository.stockIn(inventoryId, merchantId, storeId, 50L)).thenReturn(1);

        adjustStockService.adjust(cmd);

        ArgumentCaptor<StockMovement> movement = ArgumentCaptor.forClass(StockMovement.class);
        InOrder order = inOrder(timeouts, accessGuard, stockMovementRepository, repository, inventoryMapper);
        order.verify(timeouts).applyLocal(Duration.ofSeconds(3), Duration.ofSeconds(5));
        order.verify(accessGuard).requireEditor(ACTOR, merchantId, storeId);
        order.verify(stockMovementRepository).insertAdjustment(movement.capture());
        order.verify(repository).reload(inventoryId, merchantId, storeId);
        order.verify(repository).stockIn(inventoryId, merchantId, storeId, 50L);
        order.verify(repository).reload(inventoryId, merchantId, storeId);
        order.verify(inventoryMapper).toDetailDto(after);
        assertEquals(key, movement.getValue().getIdempotencyKey());
        assertEquals(50L, movement.getValue().getQuantity());
    }

    @Test
    @DisplayName("a repeat of the same adjustment changes no stock and answers the row as it is now (BR-INV-12)")
    void shouldAnswerARepeat() {
        AdjustStockCmd cmd = repeat(50L);
        Inventory now = buildInventory(107L, 0L);
        reloads(now);

        adjustStockService.adjust(cmd);

        verify(repository, never()).stockIn(any(), any(), any(), anyLong());
        verify(inventoryMapper).toDetailDto(now);
    }

    @Test
    @DisplayName("the key of another adjustment is refused: no stock change, no answer of the stock")
    void shouldRefuseAReusedKey() {
        AdjustStockCmd cmd = repeat(12L);

        assertThrows(IdempotencyKeyReusedException.class, () -> adjustStockService.adjust(cmd));

        verify(repository, never()).stockIn(any(), any(), any(), anyLong());
        verify(repository, never()).reload(any(), any(), any());
        verifyNoInteractions(inventoryMapper);
    }

    /** A command of 50 units whose key already made a movement of {@code stored} units. */
    private AdjustStockCmd repeat(long stored) {
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_IN, 50L);
        Inventory inventory = buildInventory(100L, 0L);
        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(inventory));
        when(stockMovementRepository.insertAdjustment(any())).thenReturn(false);
        when(stockMovementRepository.getByIdempotencyKey(inventoryId, merchantId, storeId, cmd.getIdempotencyKey()))
                .thenReturn(Optional.of(StockMovement.newInstance(inventory, StockMovementType.ADJUSTMENT_IN, stored, null, null,
                        "Test adjustment", UserId.of("kc-other"), cmd.getIdempotencyKey())));
        return cmd;
    }

    @Test
    @DisplayName("throws InsufficientStockException when STOCK_IN atomic SQL returns 0 (concurrent race)")
    void shouldThrowWhenStockInAtomicSqlReturnsZero() {
        Inventory inventory = buildInventory(100L, 0L);
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_IN, 50L);

        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(inventory));
        applied();
        when(repository.stockIn(inventoryId, merchantId, storeId, 50L)).thenReturn(0);

        // The exception rolls the movement back: StockAdjustIdempotencyIT.
        assertThrows(InsufficientStockException.class, () -> adjustStockService.adjust(cmd));
    }

    @Test
    @DisplayName("throws InsufficientStockException when STOCK_OUT atomic SQL returns 0 (concurrent race)")
    void shouldThrowWhenStockOutAtomicSqlReturnsZero() {
        Inventory inventory = buildInventory(100L, 20L); // available=80, domain passes
        AdjustStockCmd cmd = buildCmd(StockMovementType.ADJUSTMENT_OUT, 50L);

        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(inventory));
        applied();
        when(repository.stockOut(inventoryId, merchantId, storeId, 50L)).thenReturn(0);

        // The exception rolls the movement back: StockAdjustIdempotencyIT.
        assertThrows(InsufficientStockException.class, () -> adjustStockService.adjust(cmd));
    }

    @ParameterizedTest
    @EnumSource(value = StockMovementType.class, names = {"RESERVE", "RESERVE_RELEASE", "RESERVE_EXPIRE"})
    @DisplayName("order hold types are refused (400): no stock change (BR-INV-05); the movement rolls back, StockAdjustIdempotencyIT")
    void shouldRefuseHoldTypes(StockMovementType type) {
        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(buildInventory(100L, 20L)));
        applied();

        assertThrows(InvalidMovementTypeException.class, () -> adjustStockService.adjust(buildCmd(type, 5L)));

        verify(repository, never()).stockIn(any(), any(), any(), anyLong());
        verify(repository, never()).stockOut(any(), any(), any(), anyLong());
    }

    @Test
    @DisplayName("manual SALE is a stock-out (BR-INV-05)")
    void shouldAllowManualSale() {
        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.of(buildInventory(100L, 0L)));
        when(repository.stockOut(inventoryId, merchantId, storeId, 5L)).thenReturn(1);
        applied();
        when(inventoryMapper.toDetailDto(any())).thenReturn(mock(InventoryDetailDto.class));

        adjustStockService.adjust(buildCmd(StockMovementType.SALE, 5L));

        verify(repository).stockOut(inventoryId, merchantId, storeId, 5L);
    }

    @Test
    @DisplayName("the access check comes first: refused → nothing read, no stock change, no movement")
    void shouldCheckAccessFirst() {
        doThrow(new ForbiddenException()).when(accessGuard).requireEditor(ACTOR, merchantId, storeId);

        assertThrows(ForbiddenException.class,
                () -> adjustStockService.adjust(buildCmd(StockMovementType.ADJUSTMENT_IN, 10L)));

        verifyNoInteractions(repository, stockMovementRepository, inventoryMapper);
    }

    @Test
    @DisplayName("not this merchant's and store's inventory → 404, no stock change, no movement")
    void shouldNotTouchAnotherStoresInventory() {
        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId)).thenReturn(Optional.empty());

        assertThrows(InventoryNotFoundException.class,
                () -> adjustStockService.adjust(buildCmd(StockMovementType.ADJUSTMENT_IN, 10L)));

        verifyNoMoreInteractions(repository);
        verifyNoInteractions(stockMovementRepository);
    }

    @Test
    @DisplayName("the movement records who adjusted (BR-USR-07)")
    void shouldRecordTheActor() {
        when(repository.getByIdAndMerchantAndStore(inventoryId, merchantId, storeId))
                .thenReturn(Optional.of(buildInventory(100L, 0L)));
        when(repository.stockIn(inventoryId, merchantId, storeId, 5L)).thenReturn(1);
        applied();

        adjustStockService.adjust(buildCmd(StockMovementType.ADJUSTMENT_IN, 5L));

        ArgumentCaptor<StockMovement> movement = ArgumentCaptor.forClass(StockMovement.class);
        verify(stockMovementRepository).insertAdjustment(movement.capture());
        assertEquals(ACTOR, movement.getValue().getActorUserId());
    }
}
