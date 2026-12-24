package com.dotran.oms.inventory.application.service;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ReferenceId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.inventory.application.command.AdjustStockCmd;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.repository.StockMovementRepository;
import com.dotran.oms.inventory.domain.enums.StockMovementType;
import com.dotran.oms.inventory.domain.exception.IdempotencyKeyReusedException;
import com.dotran.oms.inventory.domain.exception.InsufficientStockException;
import com.dotran.oms.inventory.domain.exception.InvalidMovementTypeException;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.domain.model.StockMovement;
import com.dotran.oms.inventory.infrastructure.persistence.TransientDbFailures;
import com.dotran.oms.inventory.support.PostgresIT;
import com.dotran.oms.inventory.support.StockCommands;
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.TransactionException;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** A manual adjustment counts once per key (BR-INV-12), through the real use case, SQL and unique index. */
@DisplayName("Stock adjustment once per key (Postgres)")
class StockAdjustIdempotencyIT extends PostgresIT {

    @Autowired private AdjustStockService adjust;
    @Autowired private ReserveStockService reserve;
    @Autowired private StockMovementRepository movementRepository;
    @Autowired private DataSource dataSource;

    private final UUID merchant = UUID.randomUUID();
    private final UUID store = UUID.randomUUID();
    private final UUID product = UUID.randomUUID();
    private final UUID key = UUID.randomUUID();
    private final ExecutorService pool = Executors.newFixedThreadPool(2);
    private final List<Connection> held = new ArrayList<>();
    private UUID item;

    @BeforeEach
    void stock() {
        item = insertInventory(merchant, store, product, "PHO", 10, 0, "ACTIVE");
        grantAccess("owner", merchant, "OWNER");
        grantAccess("staff", merchant, "STAFF", store);
    }

    /** Also after a failed assertion: a lock still held here would hang the next test's TRUNCATE for good. */
    @AfterEach
    void letGo() throws SQLException {
        for (Connection c : held) {
            if (!c.isClosed()) {
                end(c, false);
            }
        }
        pool.shutdownNow();
    }

    private AdjustStockCmd.AdjustStockCmdBuilder cmd(StockMovementType type, long quantity, UUID idempotencyKey) {
        return AdjustStockCmd.builder().actor(UserId.of("owner")).merchantId(MerchantId.of(merchant)).storeId(StoreId.of(store))
                .inventoryId(InventoryId.of(item)).movementType(type).quantity(quantity).idempotencyKey(idempotencyKey);
    }

    private InventoryDetailDto in(long quantity, UUID idempotencyKey) {
        return adjust.adjust(cmd(StockMovementType.RECEIVE, quantity, idempotencyKey).build());
    }

    private InventoryDetailDto out(long quantity, UUID idempotencyKey) {
        return adjust.adjust(cmd(StockMovementType.ADJUSTMENT_OUT, quantity, idempotencyKey).build());
    }

    private int movements() {
        return count("SELECT count(*) FROM stock_movements");
    }

    /** Waits until exactly {@code n} connections wait for a lock: the overlap is real, not a matter of luck. */
    private void untilWaiting(int n) throws InterruptedException {
        for (int i = 0; i < 200; i++) {
            if (count("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'") == n) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError(n + " waiting connections never seen");
    }

    private Connection holding(String sql, Object... args) throws SQLException {
        Connection c = dataSource.getConnection();
        held.add(c);
        c.setAutoCommit(false);
        try (var st = c.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) {
                st.setObject(i + 1, args[i]);
            }
            st.executeUpdate();
        }
        return c;
    }

    private Connection holdingTheKey() throws SQLException {
        return holding("INSERT INTO inventory.stock_movements (merchant_id, store_id, inventory_id, type, quantity, idempotency_key) "
                + "VALUES (?, ?, ?, 'RECEIVE', 5, ?)", merchant, store, item, key);
    }

    private static void end(Connection c, boolean commit) throws SQLException {
        try (c) {
            if (commit) {
                c.commit();
            } else {
                c.rollback();
            }
            c.setAutoCommit(true);
        }
    }

    @Test
    @DisplayName("a repeat changes nothing and answers the stock as it is now, also after another change")
    void repeat() {
        assertThat(in(200, key).getQuantity()).isEqualTo(210);
        assertThat(in(5, UUID.randomUUID()).getQuantity()).isEqualTo(215);

        assertThat(in(200, key).getQuantity()).isEqualTo(215);

        assertThat(quantity(item)).isEqualTo(215);
        assertThat(movements()).isEqualTo(2);
    }

    @Test
    @DisplayName("every field is stored with the key; a repeat with all of them is a repeat")
    void allFields() {
        UUID reference = UUID.randomUUID();
        AdjustStockCmd full = cmd(StockMovementType.RECEIVE, 5, key).referenceType("MANUAL").referenceId(ReferenceId.of(reference))
                .reason("batch 😀").build();
        adjust.adjust(full);
        adjust.adjust(full);

        assertThat(jdbc.queryForMap("SELECT merchant_id, store_id, inventory_id, type, quantity, reference_type, reference_id, reason, "
                + "actor_user_id, idempotency_key, reservation_id FROM stock_movements"))
                .containsEntry("merchant_id", merchant).containsEntry("store_id", store).containsEntry("inventory_id", item)
                .containsEntry("type", "RECEIVE").containsEntry("quantity", 5L).containsEntry("reference_type", "MANUAL")
                .containsEntry("reference_id", reference).containsEntry("reason", "batch 😀")
                .containsEntry("actor_user_id", "owner").containsEntry("idempotency_key", key)
                .containsEntry("reservation_id", null);
        assertThat(quantity(item)).isEqualTo(15);
    }

    @Test
    @DisplayName("created_at is the movement's own time, not the database's")
    void createdAt() {
        Instant at = Instant.parse("2026-01-02T03:04:05.123456Z");
        tx.executeWithoutResult(s -> movementRepository.insertAdjustment(StockMovement.builder().merchantId(MerchantId.of(merchant))
                .storeId(StoreId.of(store)).inventoryId(InventoryId.of(item)).type(StockMovementType.RECEIVE).quantity(1L)
                .idempotencyKey(key).createdAt(at).build()));

        assertThat(jdbc.queryForObject("SELECT created_at FROM stock_movements", java.sql.Timestamp.class).toInstant()).isEqualTo(at);
    }

    @Test
    @DisplayName("take out everything, lose the answer, repeat: 200 with stock 0, not insufficient stock")
    void repeatAtZero() {
        assertThat(out(10, key).getQuantity()).isZero();
        assertThat(out(10, key).getQuantity()).isZero();
        assertThat(movements()).isEqualTo(1);
    }

    @Test
    @DisplayName("a refused adjustment leaves no movement and its key free, also for other content")
    void refusalKeepsTheKeyFree() {
        assertThatThrownBy(() -> out(20, key)).isInstanceOf(InsufficientStockException.class);
        assertThatThrownBy(() -> adjust.adjust(cmd(StockMovementType.RESERVE, 1, key).build()))
                .isInstanceOf(InvalidMovementTypeException.class);
        assertThat(movements()).isZero();

        assertThat(out(4, key).getQuantity()).isEqualTo(6);
        // The first request arrives late, after the seller corrected it: the key is taken, so it cannot count as well.
        assertThatThrownBy(() -> out(20, key)).isInstanceOf(IdempotencyKeyReusedException.class);
        assertThat(quantity(item)).isEqualTo(6);
        assertThat(movements()).isEqualTo(1);
    }

    @Test
    @DisplayName("the same key with any other content is refused and writes nothing; on another inventory it is another adjustment")
    void otherContent() {
        in(5, key);
        for (AdjustStockCmd other : List.of(cmd(StockMovementType.RECEIVE, 6, key).build(),
                cmd(StockMovementType.RETURN, 5, key).build(), cmd(StockMovementType.RECEIVE, 5, key).reason("").build(),
                cmd(StockMovementType.RECEIVE, 5, key).referenceType("MANUAL").build(),
                cmd(StockMovementType.RECEIVE, 5, key).referenceId(ReferenceId.of(UUID.randomUUID())).build())) {
            assertThatThrownBy(() -> adjust.adjust(other)).isInstanceOf(IdempotencyKeyReusedException.class);
        }
        assertThat(quantity(item)).isEqualTo(15);
        assertThat(movements()).isEqualTo(1);

        UUID second = insertInventory(merchant, store, product, "BUN", 1, 0, "ACTIVE");
        assertThat(adjust.adjust(cmd(StockMovementType.RECEIVE, 5, key).inventoryId(InventoryId.of(second)).build()).getQuantity())
                .isEqualTo(6);
        assertThat(movements()).isEqualTo(2);
    }

    @Test
    @DisplayName("the old path has no key: two identical adjustments count twice")
    void withoutKey() {
        in(5, null);
        assertThat(in(5, null).getQuantity()).isEqualTo(20);
        assertThat(movements()).isEqualTo(2);
    }

    @Test
    @DisplayName("a repeat is checked like any adjust: STAFF 403, a stranger 404")
    void repeatByOthers() {
        in(5, key);
        assertThatThrownBy(() -> adjust.adjust(cmd(StockMovementType.RECEIVE, 5, key).actor(UserId.of("staff")).build()))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> adjust.adjust(cmd(StockMovementType.RECEIVE, 5, key).actor(UserId.of("nobody")).build()))
                .isInstanceOf(InventoryNotFoundException.class);
    }

    @Test
    @DisplayName("two requests with one key at the same moment: counted once, and both answers include a change made meanwhile")
    void sameKeyAtOnce() throws Exception {
        Connection other = holding("UPDATE inventory.inventories SET quantity = quantity + 100 WHERE id = ?", item);
        Future<InventoryDetailDto> first = pool.submit(() -> in(5, key));   // wrote its movement, waits for the inventory row
        untilWaiting(1);
        Future<InventoryDetailDto> second = pool.submit(() -> in(5, key));  // waits for the first one's key
        untilWaiting(2);
        end(other, true);

        assertThat(first.get(5, TimeUnit.SECONDS).getQuantity()).isEqualTo(115);
        assertThat(second.get(5, TimeUnit.SECONDS).getQuantity()).isEqualTo(115);
        assertThat(quantity(item)).isEqualTo(115);
        assertThat(movements()).isEqualTo(1);
    }

    @Test
    @DisplayName("the first request with the key rolls back: the waiting one applies, on the stock as it is then")
    void firstRollsBack() throws Exception {
        Connection first = holdingTheKey();
        Future<InventoryDetailDto> second = pool.submit(() -> out(15, key)); // read the stock at 10, waits for the key
        untilWaiting(1);
        jdbc.update("UPDATE inventories SET quantity = 20 WHERE id = ?", item);
        end(first, false);

        assertThat(second.get(5, TimeUnit.SECONDS).getQuantity()).isEqualTo(5);
        assertThat(movements()).isEqualTo(1);
    }

    @Test
    @DisplayName("a key or an inventory row held too long: busy after 3 s, nothing written, and the same key works afterwards")
    void busy() throws Exception {
        Connection keyHeld = holdingTheKey();
        UUID second = insertInventory(merchant, store, product, "BUN", 1, 0, "ACTIVE");
        Connection rowHeld = holding("UPDATE inventory.inventories SET quantity = quantity WHERE id = ?", second);
        AdjustStockCmd onRow = cmd(StockMovementType.RECEIVE, 5, key).inventoryId(InventoryId.of(second)).build();

        for (Future<?> f : List.of(pool.submit(() -> in(5, key)), pool.submit(() -> adjust.adjust(onRow)))) {
            assertThatThrownBy(() -> f.get(8, TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class)
                    .satisfies(e -> assertThat(TransientDbFailures.isTransient(e.getCause())).isTrue())
                    // What InventoryExceptionHandler catches: anything else would be a 500.
                    .satisfies(e -> assertThat(e.getCause()).isInstanceOfAny(DataAccessException.class, TransactionException.class,
                            PersistenceException.class));
        }
        end(keyHeld, false);
        end(rowHeld, false);
        assertThat(movements()).isZero();
        assertThat(quantity(item)).isEqualTo(10);

        assertThat(in(5, key).getQuantity()).isEqualTo(15);
        assertThat(adjust.adjust(onRow).getQuantity()).isEqualTo(6);
    }

    @Test
    @DisplayName("an adjust and a reserve of one inventory wait for each other in both orders, without a deadlock")
    void withReserve() throws Exception {
        StockCommands commands = new StockCommands(merchant, store, product);
        for (boolean adjustFirst : new boolean[]{true, false}) {
            Runnable doAdjust = () -> in(5, UUID.randomUUID());
            Runnable doReserve = () -> reserve.reserve(commands.reserve(UUID.randomUUID(), commands.line(UUID.randomUUID(), "PHO", 2)));
            Future<?>[] waiting = new Future<?>[1];
            tx.executeWithoutResult(s -> {
                (adjustFirst ? doAdjust : doReserve).run();
                waiting[0] = pool.submit(adjustFirst ? doReserve : doAdjust);
                try {
                    untilWaiting(1);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            });
            waiting[0].get(5, TimeUnit.SECONDS);
        }
        assertThat(quantity(item)).isEqualTo(20);
        assertThat(reserved(item)).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM stock_movements WHERE idempotency_key IS NOT NULL")).isEqualTo(2);
        assertThat(movements()).isEqualTo(4);
    }

    @Test
    @DisplayName("V9: the unique index covers one inventory and only rows with a key")
    void index() {
        assertThat(jdbc.queryForObject("SELECT indexdef FROM pg_indexes WHERE indexname = 'uk_stock_movement_idempotency_key'", String.class))
                .contains("UNIQUE").contains("(inventory_id, idempotency_key)").contains("WHERE (idempotency_key IS NOT NULL)");
    }
}
