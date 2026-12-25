package com.dotran.oms.inventory.infrastructure.persistence;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.inventory.application.command.GetAvailabilityCmd;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityDto;
import com.dotran.oms.inventory.application.dto.availability.StockKey;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.service.AvailabilityBusyException;
import com.dotran.oms.inventory.application.service.ReserveStockService;
import com.dotran.oms.inventory.application.usecase.inventory.GetAvailabilityUseCase;
import com.dotran.oms.inventory.support.PostgresIT;
import com.dotran.oms.inventory.support.StockCommands;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/** The cart's read on Postgres: exact rows, the cut number, one statement, the index, no lock, the deadline and the permits. */
@TestPropertySource(properties = "spring.datasource.hikari.maximum-pool-size=14")
@DisplayName("availability on Postgres")
class AvailabilityIT extends PostgresIT {

    @Autowired private GetAvailabilityUseCase availability;
    @Autowired private InventoryRepository inventories;
    @Autowired private ReserveStockService reserveService;
    @Autowired private DataSource dataSource;

    private final UUID merchantA = UUID.randomUUID();
    private final UUID merchantB = UUID.randomUUID();
    private final UUID storeA = UUID.randomUUID();
    private final UUID storeB = UUID.randomUUID();
    private final UUID product = UUID.randomUUID();
    private ExecutorService threads;

    @BeforeEach
    void setUp() {
        threads = Executors.newCachedThreadPool();
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        threads.shutdownNow();
        assertThat(threads.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }

    private static GetAvailabilityCmd.StoreItems items(UUID merchant, UUID store, String... codes) {
        return new GetAvailabilityCmd.StoreItems(MerchantId.of(merchant), StoreId.of(store), Arrays.asList(codes));
    }

    private List<AvailabilityDto.StoreItems> read(GetAvailabilityCmd.StoreItems... items) {
        return availability.get(new GetAvailabilityCmd(List.of(items))).stores();
    }

    private UUID stock(UUID merchant, UUID store, String sku, long quantity, long reserved, String status) {
        return insertInventory(merchant, store, product, sku, quantity, reserved, status);
    }

    @Test
    @DisplayName("exactly the asked rows: the same code in two stores, and another merchant's store looks like no row")
    void exactRows() {
        UUID productB = UUID.randomUUID();
        stock(merchantA, storeA, "TEA", 5, 3, "ACTIVE");
        insertInventory(merchantB, storeB, productB, "TEA", 9, 0, "INACTIVE");
        insertInventory(merchantB, storeB, productB, "CAKE", 9, 0, "ACTIVE");

        List<AvailabilityDto.StoreItems> stores = read(items(merchantB, storeB, "TEA"), items(merchantA, storeA, "CAKE", "TEA"));

        assertThat(stores).containsExactly(
                new AvailabilityDto.StoreItems(merchantB, storeB, List.of(new AvailabilityDto.Item("TEA", true, productB, false, 9))),
                new AvailabilityDto.StoreItems(merchantA, storeA, List.of(AvailabilityDto.Item.notFound("CAKE"),
                        new AvailabilityDto.Item("TEA", true, product, true, 2))));
        // swapped merchants, both of them in the request: nothing
        assertThat(read(items(merchantA, storeB, "TEA"), items(merchantB, storeA, "TEA"))).allSatisfy(s ->
                assertThat(s.skus()).containsExactly(AvailabilityDto.Item.notFound("TEA")));
        // the port itself keeps the exact keys (system rule 4), whatever its caller does with them
        assertThat(inventories.findAvailability(List.of(
                new StockKey(MerchantId.of(merchantA), StoreId.of(storeB), SKU.of("TEA")),
                new StockKey(MerchantId.of(merchantA), StoreId.of(storeA), SKU.of("CAKE"))))).isEmpty();
    }

    @Test
    @DisplayName("available = quantity - reserved, never more than 99; the port already returns the cut number")
    void cutNumber() {
        long[][] stock = {{0, 0, 0}, {5, 5, 0}, {5, 0, 5}, {100, 1, 99}, {100, 0, 99}, {5_000_000_000L, 0, 99}};
        List<StockKey> keys = new ArrayList<>();
        for (int i = 0; i < stock.length; i++) {
            stock(merchantA, storeA, "S" + i, stock[i][0], stock[i][1], "ACTIVE");
            keys.add(new StockKey(MerchantId.of(merchantA), StoreId.of(storeA), SKU.of("S" + i)));
        }
        assertThat(inventories.findAvailability(keys)).hasSize(stock.length).allSatisfy(row ->
                assertThat((long) row.available()).as(row.sku()).isEqualTo(stock[Integer.parseInt(row.sku().substring(1))][2]));
    }

    @Test
    @DisplayName("codes with a comma, quotes, a backslash, braces, spaces or the word NULL are matched exactly")
    void unusualCodes() {
        String[] codes = {"a,b", "\"", "\\", "{x}", "NULL", " lead", "trail ", "'; --", "trà"};
        for (String code : codes) {
            stock(merchantA, storeA, code, 1, 0, "ACTIVE");
        }
        List<AvailabilityDto.Item> found = read(items(merchantA, storeA, codes)).get(0).skus();
        assertThat(found).extracting(AvailabilityDto.Item::sku).containsExactly(codes);
        assertThat(found).allMatch(AvailabilityDto.Item::found);
        assertThat(read(items(merchantA, storeA, "a", "b", "null", "lead", "trail", "x", null)).get(0).skus())
                .noneMatch(AvailabilityDto.Item::found);
    }

    @Test
    @DisplayName("half of an emoji is not found and breaks nothing, also next to the code '?'")
    void unpairedSurrogate() {
        stock(merchantA, storeA, "?", 1, 0, "ACTIVE");
        assertThat(read(items(merchantA, storeA, "\ud83d", "?")).get(0).skus()).containsExactly(
                AvailabilityDto.Item.notFound("\ud83d"), new AvailabilityDto.Item("?", true, product, true, 1));
        assertThat(read(items(merchantA, storeA, "\ud83d")).get(0).skus()).noneMatch(AvailabilityDto.Item::found);
    }

    /** Statements the database has run for this read, from the server itself: Hibernate's and JDBC's alike. */
    private long statements(GetAvailabilityCmd.StoreItems... items) {
        jdbc.execute("CREATE EXTENSION IF NOT EXISTS pg_stat_statements");
        jdbc.execute("SELECT pg_stat_statements_reset()");
        read(items);
        return jdbc.queryForObject("SELECT coalesce(sum(calls), 0) FROM pg_stat_statements WHERE query ILIKE 'select%' "
                + "AND query NOT ILIKE '%pg_stat_statements%'", Long.class);
    }

    @Test
    @DisplayName("one statement, for 1 store and for 10 stores with 100 codes")
    void oneStatement() {
        GetAvailabilityCmd.StoreItems[] ten = new GetAvailabilityCmd.StoreItems[10];
        for (int s = 0; s < 10; s++) {
            UUID store = UUID.randomUUID();
            String[] codes = new String[10];
            for (int i = 0; i < 10; i++) {
                codes[i] = "SKU" + i;
                stock(merchantA, store, codes[i], i, 0, "ACTIVE");
            }
            ten[s] = items(merchantA, store, codes);
        }
        assertThat(statements(ten[0])).isEqualTo(1);
        assertThat(statements(ten)).isEqualTo(1);
        assertThat(read(ten)).allSatisfy(s -> assertThat(s.skus()).hasSize(10).allMatch(AvailabilityDto.Item::found));
    }

    @Test
    @DisplayName("query plan (after ANALYZE, seq scans off): the rows by uk_inventory_store_sku")
    void plan() {
        // The same codes in many stores, as in real life: by the code alone there would be 20 rows to filter.
        for (int i = 0; i < 300; i++) {
            stock(merchantA, new UUID(1, i % 20), "S" + i / 20, 1, 0, "ACTIVE");
        }
        jdbc.execute("ANALYZE inventories");
        String plan = tx.execute(s -> {
            jdbc.execute("SET LOCAL enable_seqscan = off");
            return String.join("\n", jdbc.query((Connection c) -> {
                PreparedStatement ps = c.prepareStatement("EXPLAIN " + InventoryPersistenceAdapter.AVAILABILITY);
                ps.setArray(1, c.createArrayOf("uuid", new Object[]{merchantA, merchantB}));
                ps.setArray(2, c.createArrayOf("uuid", new Object[]{new UUID(1, 1), new UUID(1, 2)}));
                ps.setArray(3, c.createArrayOf("text", new Object[]{"S1", "S2"}));
                return ps;
            }, (ResultSet rs, int i) -> rs.getString(1)));
        });
        assertThat(plan).contains("uk_inventory_store_sku").doesNotContain("Seq Scan");
    }

    @Test
    @DisplayName("a reserve that is not committed does not hold up the read, which still sees the old number")
    void readDoesNotWait() {
        UUID id = stock(merchantA, storeA, "TEA", 5, 0, "ACTIVE");
        tx.executeWithoutResult(s -> {
            assertThat(inventories.reserve(InventoryId.of(id), MerchantId.of(merchantA), StoreId.of(storeA), 3)).isEqualTo(1);
            // On another thread, so on another connection.
            assertThat(CompletableFuture.supplyAsync(() -> read(items(merchantA, storeA, "TEA")), threads)
                    .orTimeout(1, TimeUnit.SECONDS).join().get(0).skus().get(0).available()).isEqualTo(5);
        });
        assertThat(read(items(merchantA, storeA, "TEA")).get(0).skus().get(0).available()).isEqualTo(2);
    }

    @Test
    @DisplayName("a read whose transaction is still open does not hold up a reserve of the same row")
    void reserveDoesNotWait() {
        UUID id = stock(merchantA, storeA, "TEA", 5, 0, "ACTIVE");
        StockCommands commands = new StockCommands(merchantA, storeA, product);
        tx.executeWithoutResult(s -> {
            assertThat(inventories.findAvailability(List.of(new StockKey(MerchantId.of(merchantA), StoreId.of(storeA),
                    SKU.of("TEA"))))).hasSize(1);
            CompletableFuture.runAsync(() -> reserveService.reserve(commands.reserve(UUID.randomUUID(),
                    commands.line(UUID.randomUUID(), "TEA", 3))), threads).orTimeout(2, TimeUnit.SECONDS).join();
        });
        assertThat(reserved(id)).isEqualTo(3);
    }

    /** Holds a lock that every read waits for, runs {@code work}, then lets go. */
    private void whileReadsHang(Runnable work) throws Exception {
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> holder = CompletableFuture.runAsync(() -> tx.executeWithoutResult(s -> {
            jdbc.execute("LOCK TABLE inventories IN ACCESS EXCLUSIVE MODE");
            locked.countDown();
            try {
                // Bounded: a lock left behind would block the next test's TRUNCATE.
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }), threads);
        try {
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
            work.run();
        } finally {
            release.countDown();
        }
        holder.get(10, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("a blocked query is cut off within about 2 s, is a 503 (transient), and the next reads work")
    void deadline() throws Exception {
        whileReadsHang(() -> {
            long start = System.nanoTime();
            Throwable failure = catchThrowable(() -> read(items(merchantA, storeA, "X")));
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(900), Duration.ofSeconds(4));
            assertThat(failure).isNotNull().isNotInstanceOf(AvailabilityBusyException.class);
            assertThat(TransientDbFailures.isTransient(failure)).as("%s", failure).isTrue();
        });
        for (int i = 0; i < 5; i++) {
            assertThat(read(items(merchantA, storeA, "X"))).hasSize(1);
        }
    }

    @Test
    @DisplayName("20 reads while the database hangs: 4 hold a connection, 16 are refused, and other work still gets its connection")
    void flood() throws Exception {
        HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
        AtomicInteger refused = new AtomicInteger();
        List<CompletableFuture<Void>> reads = new ArrayList<>();
        whileReadsHang(() -> {
            for (int i = 0; i < 20; i++) {
                reads.add(CompletableFuture.runAsync(() -> {
                    try {
                        read(items(merchantA, storeA, "X"));
                    } catch (AvailabilityBusyException e) {
                        refused.incrementAndGet();
                    }
                }, threads));
            }
            long deadline = System.nanoTime() + Duration.ofMillis(1500).toNanos();
            while (refused.get() < 16 && System.nanoTime() < deadline) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            assertThat(refused).hasValue(16);
            assertThat(pool.getHikariPoolMXBean().getActiveConnections()).as("the lock and 4 reads").isEqualTo(5);
            assertThat(count("SELECT count(*) FROM stock_reservation_orders")).isZero();
        });
        CompletableFuture.allOf(reads.toArray(CompletableFuture[]::new)).get(10, TimeUnit.SECONDS);
        assertThat(read(items(merchantA, storeA, "X"))).hasSize(1);
    }
}
