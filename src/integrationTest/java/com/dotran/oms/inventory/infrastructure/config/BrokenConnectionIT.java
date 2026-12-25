package com.dotran.oms.inventory.infrastructure.config;

import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.inventory.infrastructure.persistence.TransientDbFailures;
import com.dotran.oms.inventory.support.PostgresIT;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.test.context.TestPropertySource;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * A database that stops answering in the middle of a listener's transaction (the container is frozen): the pool's
 * {@code socketTimeout} ends the statement, and the error handler sees a connection failure, retried without limit and never
 * dead-lettered. By every way this service talks to the database, because Spring translates only some of them.
 */
@TestPropertySource(properties = "spring.datasource.hikari.data-source-properties.socketTimeout=2")
@DisplayName("A connection that dies under a listener (Postgres)")
class BrokenConnectionIT extends PostgresIT {

    @Autowired private TransactionTimeoutRepository timeouts;
    @Autowired private InventoryRepository inventories;

    /** Runs {@code statement} on a connection whose server stops answering after the transaction has started. */
    private void assertConnectionFailure(Runnable statement) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        long start = System.nanoTime();
        failure.set(catchThrowable(() -> tx.executeWithoutResult(s -> {
            jdbc.queryForObject("SELECT 1", Integer.class);
            whileFrozen(statement);
        })));
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
        assertThat(failure.get()).isNotNull();
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(
                new ListenerExecutionFailedException("listener failed", failure.get()))).as("%s", failure.get()).isTrue();
        // On REST the same failure is a 503, try again (InventoryExceptionHandler).
        assertThat(TransientDbFailures.isTransient(failure.get())).as("%s", failure.get()).isTrue();
        // The pool replaces the dead connection.
        assertThat(count("SELECT 1")).isEqualTo(1);
    }

    @Test
    @DisplayName("applyLocal, the first statement of every stock command (EntityManager, not translated by Spring)")
    void applyLocal() {
        assertConnectionFailure(() -> {
            Throwable own = catchThrowable(() -> timeouts.applyLocal(Duration.ofSeconds(3), Duration.ofSeconds(5)));
            // Before the rollback adds its own failure: this one alone is recognised too.
            assertThat(KafkaErrorHandlingConfig.isConnectionFailure(own)).as("%s", own).isTrue();
            throw new IllegalStateException(own);
        });
    }

    @Test
    @DisplayName("a repository query")
    void repository() {
        assertConnectionFailure(() -> inventories.getByProductId(ProductId.of(UUID.randomUUID())));
    }

    @Test
    @DisplayName("the commit")
    void commit() {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        whileFrozenAtCommit(failure);
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(failure.get())).as("%s", failure.get()).isTrue();
        assertThat(count("SELECT 1")).isEqualTo(1);
    }

    /** The transaction has written, and the server stops answering before the commit. */
    private void whileFrozenAtCommit(AtomicReference<Throwable> failure) {
        var status = tx.getTransactionManager().getTransaction(tx);
        jdbc.update("INSERT INTO product_catalog_versions (product_id, merchant_id, store_id, version) VALUES (?, ?, ?, 0)",
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        whileFrozen(() -> failure.set(catchThrowable(() -> tx.getTransactionManager().commit(status))));
    }

    @Test
    @DisplayName("JdbcTemplate")
    void jdbcTemplate() {
        assertConnectionFailure(() -> jdbc.queryForObject("SELECT 1", Integer.class));
    }
}
