package com.dotran.oms.inventory.application.service;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.inventory.application.command.GetAvailabilityCmd;
import com.dotran.oms.inventory.application.config.AvailabilityProperties;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityDto;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityRow;
import com.dotran.oms.inventory.application.dto.availability.StockKey;
import com.dotran.oms.inventory.application.metrics.AvailabilityMetrics;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.domain.enums.InventoryStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("GetAvailabilityService")
class GetAvailabilityServiceTest {

    @Mock private InventoryRepository inventories;
    @Mock private AvailabilityMetrics metrics;
    @Mock private PlatformTransactionManager transactions;

    private final MerchantId merchantA = MerchantId.newMerchantId();
    private final MerchantId merchantB = MerchantId.newMerchantId();
    private final StoreId storeA = StoreId.newStoreId();
    private final StoreId storeB = StoreId.newStoreId();

    private GetAvailabilityService service;

    @BeforeEach
    void setUp() {
        service = service(4, Duration.ofMillis(200));
    }

    private GetAvailabilityService service(int permits, Duration wait) {
        AvailabilityProperties properties = new AvailabilityProperties();
        properties.setPermits(permits);
        properties.setPermitWait(wait);
        return new GetAvailabilityService(inventories, metrics, transactions, properties);
    }

    private static GetAvailabilityCmd.StoreItems items(MerchantId merchant, StoreId store, String... codes) {
        return new GetAvailabilityCmd.StoreItems(merchant, store, Arrays.asList(codes));
    }

    private static GetAvailabilityCmd cmd(GetAvailabilityCmd.StoreItems... items) {
        return new GetAvailabilityCmd(List.of(items));
    }

    private static AvailabilityRow row(StoreId store, String sku, UUID product, InventoryStatus status, int available) {
        return new AvailabilityRow(store.getValue(), sku, product, status, available);
    }

    @Test
    @DisplayName("stores and distinct codes in request order; the same code in two stores gets each store's own row")
    void facts() {
        UUID teaOfA = UUID.randomUUID();
        UUID teaOfB = UUID.randomUUID();
        when(inventories.findAvailability(any())).thenReturn(List.of(row(storeB, "TEA", teaOfB, InventoryStatus.INACTIVE, 7),
                row(storeA, "TEA", teaOfA, InventoryStatus.ACTIVE, 2)));

        AvailabilityDto dto = service.get(cmd(items(merchantA, storeA, "TEA", "GONE", "TEA", "tea"), items(merchantB, storeB, "TEA")));

        assertThat(dto).isEqualTo(new AvailabilityDto(List.of(
                new AvailabilityDto.StoreItems(merchantA.getValue(), storeA.getValue(), List.of(
                        new AvailabilityDto.Item("TEA", true, teaOfA, true, 2),
                        new AvailabilityDto.Item("GONE", false, null, null, null),
                        new AvailabilityDto.Item("tea", false, null, null, null))),
                new AvailabilityDto.StoreItems(merchantB.getValue(), storeB.getValue(), List.of(
                        new AvailabilityDto.Item("TEA", true, teaOfB, false, 7))))));
        verify(inventories).findAvailability(List.of(new StockKey(merchantA, storeA, SKU.of("TEA")),
                new StockKey(merchantA, storeA, SKU.of("GONE")), new StockKey(merchantA, storeA, SKU.of("tea")),
                new StockKey(merchantB, storeB, SKU.of("TEA"))));
    }

    @Test
    @DisplayName("null, blank, 101-character and NUL codes: not found, never queried; a request with nothing else takes no connection")
    void impossibleCodes() {
        AvailabilityDto dto = service.get(cmd(items(merchantA, storeA, null, " ", "X".repeat(101), "A\u0000B")));

        assertThat(dto.stores().get(0).skus()).hasSize(4).noneMatch(AvailabilityDto.Item::found);
        verifyNoInteractions(inventories, transactions);

        String longest = "X".repeat(100);
        assertThat(service.get(cmd(items(merchantA, storeA, null, longest))).stores().get(0).skus())
                .extracting(AvailabilityDto.Item::sku).containsExactly(null, longest);
        verify(inventories).findAvailability(List.of(new StockKey(merchantA, storeA, SKU.of(longest))));
    }

    @Test
    @DisplayName("a row that comes back twice counts once")
    void repeatedRow() {
        AvailabilityRow row = row(storeA, "?", UUID.randomUUID(), InventoryStatus.ACTIVE, 1);
        when(inventories.findAvailability(any())).thenReturn(List.of(row, row));
        assertThat(service.get(cmd(items(merchantA, storeA, "?", "\ud83d"))).stores().get(0).skus())
                .containsExactly(AvailabilityDto.Item.of(row), AvailabilityDto.Item.notFound("\ud83d"));
    }

    @Test
    @DisplayName("the transaction is read-only and ends after 2 s")
    void transaction() {
        service.get(cmd(items(merchantA, storeA, "X")));
        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactions).getTransaction(definition.capture());
        assertThat(definition.getValue().isReadOnly()).isTrue();
        assertThat(definition.getValue().getTimeout()).isEqualTo(2);
    }

    @Test
    @DisplayName("the permit is free again after a read, also after one that failed; a failure is not counted as refused")
    void permitReleased() {
        service = service(1, Duration.ZERO);
        when(inventories.findAvailability(any())).thenThrow(new IllegalStateException("db"));
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> service.get(cmd(items(merchantA, storeA, "X")))).hasMessage("db");
        }
        verify(transactions, times(3)).getTransaction(any());
        verifyNoInteractions(metrics);
    }

    @Test
    @DisplayName("no free permit: busy and counted, and no transaction (so no connection) was asked for; a free one is used again")
    void busy() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        when(inventories.findAvailability(any())).thenAnswer(i -> {
            reading.countDown();
            assertThat(go.await(10, TimeUnit.SECONDS)).isTrue();
            return List.of();
        });
        service = service(1, Duration.ofMillis(50));
        CompletableFuture<AvailabilityDto> first = CompletableFuture.supplyAsync(() -> service.get(cmd(items(merchantA, storeA, "X"))));
        assertThat(reading.await(10, TimeUnit.SECONDS)).isTrue();

        assertThatThrownBy(() -> service.get(cmd(items(merchantA, storeA, "X")))).isInstanceOf(AvailabilityBusyException.class);
        verify(transactions, times(1)).getTransaction(any());
        verify(metrics, times(1)).refused();

        go.countDown();
        assertThat(first.get(10, TimeUnit.SECONDS).stores()).hasSize(1);
        assertThat(service.get(cmd(items(merchantA, storeA, "X"))).stores()).hasSize(1);
    }

    @Test
    @DisplayName("interrupted while it waits: busy, the thread stays interrupted, nothing read")
    void interrupted() {
        Thread.currentThread().interrupt();
        try {
            assertThatThrownBy(() -> service.get(cmd(items(merchantA, storeA, "X")))).isInstanceOf(AvailabilityBusyException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
        verify(transactions, never()).getTransaction(any());
    }
}
