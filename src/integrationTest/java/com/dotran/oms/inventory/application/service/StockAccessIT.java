package com.dotran.oms.inventory.application.service;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.inventory.application.command.AdjustStockCmd;
import com.dotran.oms.inventory.application.command.ListStockMovementsCmd;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import com.dotran.oms.inventory.application.dto.StockMovementDto;
import com.dotran.oms.inventory.application.dto.StockMovementPage;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.infrastructure.persistence.MemberAccessPersistenceAdapter;
import com.dotran.oms.inventory.support.PostgresIT;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Who may read and adjust a store's stock, through the real use cases, SQL and constraints (ADR 0008, BR-USR-06). */
@DisplayName("Stock access by role (Postgres)")
class StockAccessIT extends PostgresIT {

    @Autowired private AdjustStockService adjust;
    @Autowired private LoadInventoryService load;
    @Autowired private GetStockMovementService movements;
    @Autowired private DataSource dataSource;

    private final UUID merchant = UUID.randomUUID();
    private final UUID store = UUID.randomUUID();
    private final UUID otherStore = UUID.randomUUID();
    private final UUID foreignMerchant = UUID.randomUUID();
    private final UUID foreignStore = UUID.randomUUID();
    private final UUID product = UUID.randomUUID();
    private UUID item;
    private UUID foreignItem;

    @BeforeEach
    void stockAndMembers() {
        item = insertInventory(merchant, store, product, "PHO", 10, 0, "ACTIVE");
        foreignItem = insertInventory(foreignMerchant, foreignStore, product, "PHO", 10, 0, "ACTIVE");
        grantAccess("owner", merchant, "OWNER");
        grantAccess("manager", merchant, "MANAGER", store);
        grantAccess("staff", merchant, "STAFF", store);
        grantAccess("other-manager", merchant, "MANAGER", otherStore);
        grantAccess("no-stores", merchant, "MANAGER");
        grantAccess("stranger", foreignMerchant, "OWNER");
        grantAccess("removed", merchant, "MANAGER", store);
        jdbc.update("UPDATE merchant_member_access SET active = false, store_ids = '{}' WHERE user_id = 'removed'");
    }

    private InventoryDetailDto adjust(String user, UUID m, UUID s, UUID id, StockMovementType type, long quantity) {
        return adjust.adjust(AdjustStockCmd.builder().actor(UserId.of(user)).merchantId(MerchantId.of(m)).storeId(StoreId.of(s))
                .inventoryId(InventoryId.of(id)).movementType(type).quantity(quantity).reason("it").build());
    }

    private InventoryDetailDto read(String user, UUID m, UUID s, UUID id) {
        return load.loadInStore(UserId.of(user), MerchantId.of(m), StoreId.of(s), InventoryId.of(id));
    }

    private List<InventoryDetailDto> product(String user, UUID m, UUID s) {
        return load.loadProductInStore(UserId.of(user), MerchantId.of(m), StoreId.of(s), ProductId.of(product));
    }

    private StockMovementPage page(String user, UUID m, UUID s, UUID id, int size, StockMovementCursor after) {
        return movements.page(new ListStockMovementsCmd(UserId.of(user), MerchantId.of(m), StoreId.of(s), InventoryId.of(id),
                size, after));
    }

    private void notFound(ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(InventoryNotFoundException.class).hasMessage("Inventory not found");
    }

    private void assertNothingWritten() {
        assertThat(quantity(item)).isEqualTo(10);
        assertThat(quantity(foreignItem)).isEqualTo(10);
        assertThat(count("SELECT count(*) FROM stock_movements")).isZero();
    }

    @Test
    @DisplayName("OWNER and the store's MANAGER adjust, and the movement names them; STAFF: 403, nothing written")
    void adjustByRole() {
        assertThatThrownBy(() -> adjust("staff", merchant, store, item, StockMovementType.RECEIVE, 5))
                .isInstanceOf(ForbiddenException.class);
        // The role is refused before the row is read: 403 does not say whether the inventory exists.
        assertThatThrownBy(() -> adjust("staff", merchant, store, UUID.randomUUID(), StockMovementType.RECEIVE, 5))
                .isInstanceOf(ForbiddenException.class);
        assertNothingWritten();

        assertThat(adjust("owner", merchant, store, item, StockMovementType.RECEIVE, 5).getQuantity()).isEqualTo(15);
        assertThat(adjust("manager", merchant, store, item, StockMovementType.ADJUSTMENT_OUT, 3).getQuantity()).isEqualTo(12);
        assertThat(quantity(item)).isEqualTo(12);
        assertThat(jdbc.queryForList("SELECT actor_user_id FROM stock_movements ORDER BY created_at, id", String.class))
                .containsExactly("owner", "manager");
    }

    @Test
    @DisplayName("every role of the store reads; the page and the old path show the same movements")
    void readByRole() {
        adjust("owner", merchant, store, item, StockMovementType.RECEIVE, 5);
        for (String user : List.of("owner", "manager", "staff")) {
            assertThat(read(user, merchant, store, item).getQuantity()).as(user).isEqualTo(15);
            assertThat(product(user, merchant, store)).as(user).extracting(InventoryDetailDto::getId).containsExactly(item);
            assertThat(page(user, merchant, store, item, 20, null).items()).as(user).hasSize(1);
            assertThat(movements.getStockMovements(UserId.of(user), InventoryId.of(item))).as(user).hasSize(1);
        }
    }

    @Test
    @DisplayName("another store's member, a member without stores, a removed one, a stranger, an unknown user: 404 everywhere, nothing written")
    void outsiders() {
        for (String user : List.of("other-manager", "no-stores", "removed", "stranger", "nobody")) {
            notFound(() -> adjust(user, merchant, store, item, StockMovementType.RECEIVE, 5));
            notFound(() -> read(user, merchant, store, item));
            notFound(() -> product(user, merchant, store));
            notFound(() -> page(user, merchant, store, item, 20, null));
            // Old path: a refused caller and an unknown id are the same answer.
            notFound(() -> movements.getStockMovements(UserId.of(user), InventoryId.of(item)));
            notFound(() -> movements.getStockMovements(UserId.of(user), InventoryId.of(UUID.randomUUID())));
        }
        assertNothingWritten();
    }

    @Test
    @DisplayName("an OWNER passes the guard for any store id, so the queries keep another merchant's rows out")
    void ownerNamingAForeignStore() {
        for (UUID s : List.of(foreignStore, store)) {
            notFound(() -> adjust("owner", merchant, s, foreignItem, StockMovementType.RECEIVE, 5));
            notFound(() -> read("owner", merchant, s, foreignItem));
            notFound(() -> page("owner", merchant, s, foreignItem, 20, null));
        }
        notFound(() -> adjust("owner", foreignMerchant, foreignStore, foreignItem, StockMovementType.RECEIVE, 5));
        notFound(() -> adjust("owner", merchant, otherStore, item, StockMovementType.RECEIVE, 5));
        notFound(() -> movements.getStockMovements(UserId.of("owner"), InventoryId.of(foreignItem)));
        assertThat(product("owner", merchant, foreignStore)).isEmpty();
        assertNothingWritten();
    }

    @Test
    @DisplayName("pages follow time, not ids: two connections take ids from different blocks; no gap, no repeat, no foreign row")
    void pagesFollowTime() throws SQLException {
        Instant start = Instant.parse("2026-12-24T08:00:00.123456Z");
        try (Connection a = dataSource.getConnection(); Connection b = dataSource.getConnection()) {
            for (int i = 0; i < 11; i++) {
                // Three rows share each instant, to the microsecond: the id breaks the tie.
                insertMovement(i % 2 == 0 ? a : b, merchant, store, item, start.plusNanos(1_000L * (i / 3)));
            }
            insertMovement(a, foreignMerchant, foreignStore, foreignItem, start);
        }
        List<Long> expected = jdbc.queryForList("SELECT id FROM stock_movements WHERE inventory_id = ? "
                + "ORDER BY created_at DESC, id DESC", Long.class, item);
        assertThat(expected).as("the ids must not follow time, or this proves nothing")
                .isNotEqualTo(expected.stream().sorted(Comparator.reverseOrder()).toList());

        List<Long> read = new ArrayList<>();
        StockMovementCursor after = null;
        int pages = 0;
        do {
            StockMovementPage page = page("staff", merchant, store, item, 2, after);
            page.items().stream().map(StockMovementDto::getId).forEach(read::add);
            after = page.next();
            pages++;
        } while (after != null && pages < 20);

        assertThat(read).containsExactlyElementsOf(expected).hasSize(11);
        assertThat(pages).isEqualTo(6);
    }

    private static void insertMovement(Connection c, UUID m, UUID s, UUID id, Instant at) throws SQLException {
        try (var insert = c.prepareStatement("INSERT INTO inventory.stock_movements (merchant_id, store_id, inventory_id, type, "
                + "quantity, created_at) VALUES (?, ?, ?, 'RECEIVE', 1, ?)")) {
            insert.setObject(1, m);
            insert.setObject(2, s);
            insert.setObject(3, id);
            insert.setObject(4, OffsetDateTime.ofInstant(at, ZoneOffset.UTC));
            insert.executeUpdate();
        }
    }

    @Test
    @DisplayName("the access check and the movement page can each run on their index")
    void queryPlans() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.execute("SET enable_seqscan = off");
            try {
                String role = MemberAccessPersistenceAdapter.ACTIVE_ROLE.replace(":userId", "'owner'")
                        .replace(":merchantId", "'" + merchant + "'").replace(":storeId", "'" + store + "'");
                assertThat(plan(st, role)).contains("uk_merchant_member_access_user_merchant");
                assertThat(plan(st, "SELECT * FROM inventory.stock_movements WHERE inventory_id = '" + item + "' AND merchant_id = '"
                        + merchant + "' AND store_id = '" + store + "' AND (created_at, id) < (now(), 5) "
                        + "ORDER BY created_at DESC, id DESC LIMIT 21"))
                        .contains("Index Scan Backward using idx_stock_movement_inventory_created").doesNotContain("Sort");
            } finally {
                st.execute("RESET enable_seqscan");
            }
        }
        assertThat(count("SELECT count(*) FROM pg_indexes WHERE indexname = 'idx_stock_movement_inventory'")).isZero();
    }

    private static String plan(Statement st, String sql) throws SQLException {
        StringBuilder plan = new StringBuilder();
        try (ResultSet rs = st.executeQuery("EXPLAIN " + sql)) {
            while (rs.next()) {
                plan.append(rs.getString(1)).append('\n');
            }
        }
        return plan.toString();
    }

    @Test
    @DisplayName("a membership row held by the consumer does not make an adjust wait; after the removal commits: 404, nothing written")
    void guardNeverWaits() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        CountDownLatch held = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            Future<?> writer = pool.submit(() -> tx.executeWithoutResult(s -> {
                jdbc.update("UPDATE merchant_member_access SET active = false, store_ids = '{}', version = version + 1 "
                        + "WHERE user_id = 'manager'");
                held.countDown();
                try {
                    release.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertThat(held.await(5, TimeUnit.SECONDS)).isTrue();

            // The writer still holds the row here: a waiting guard would only return after release, 10 s later.
            long started = System.nanoTime();
            adjust("manager", merchant, store, item, StockMovementType.RECEIVE, 5);
            assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)).isLessThan(5);
            assertThat(writer.isDone()).isFalse();

            release.countDown();
            writer.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
        notFound(() -> adjust("manager", merchant, store, item, StockMovementType.RECEIVE, 5));
        assertThat(quantity(item)).isEqualTo(15);
        assertThat(count("SELECT count(*) FROM stock_movements")).isEqualTo(1);
    }
}
