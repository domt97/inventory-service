package com.dotran.oms.inventory.infrastructure.config;

import com.dotran.oms.inventory.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.inventory.support.TestMdc;
import com.dotran.oms.inventory.domain.exception.CatalogOwnershipMismatchException;
import com.dotran.oms.inventory.domain.exception.InvalidCatalogEventException;
import com.dotran.oms.inventory.domain.exception.InvalidReservationStateException;
import com.dotran.oms.inventory.domain.exception.InvalidStockCommandException;
import com.dotran.oms.inventory.domain.exception.StockCommandOwnershipMismatchException;
import com.fasterxml.jackson.core.JsonParseException;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.FixedBackOff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@DisplayName("KafkaErrorHandlingConfig")
class KafkaErrorHandlingConfigTest {

    @Mock private ConsumerRecordRecoverer deadLetter;
    @Mock private Consumer<?, ?> consumer;
    @Mock private MessageListenerContainer container;
    @Mock private MemberProjectionMetrics memberMetrics;

    private final ConsumerRecord<String, String> record = new ConsumerRecord<>("ProductUpdated", 0, 42L, "key", "value");

    private DefaultErrorHandler handler() {
        ExponentialBackOffWithMaxRetries backOff = KafkaErrorHandlingConfig.backOff();
        backOff.setInitialInterval(1L);
        backOff.setMaxInterval(1L);
        return KafkaErrorHandlingConfig.errorHandler(deadLetter, backOff, TestMdc.propagation(), memberMetrics);
    }

    /** Wraps like the listener container does, so classification has to look at the cause. */
    private static ListenerExecutionFailedException wrapped(Exception cause) {
        return new ListenerExecutionFailedException("listener failed", cause);
    }

    @Test
    @DisplayName("contract errors go to the dead-letter topic on the first failure")
    void contractErrors_recoveredImmediately() {
        for (Exception cause : new Exception[]{
                new JsonParseException(null, "bad json"),
                new InvalidCatalogEventException("bad event"),
                new CatalogOwnershipMismatchException("other merchant"),
                new InvalidStockCommandException("orderId is required"),
                new StockCommandOwnershipMismatchException("other merchant"),
                // The outbox serializer wraps a JSON failure: still a contract error, by its cause.
                new IllegalStateException("reply not serialized", new JsonParseException(null, "bad json")),
                new DataIntegrityViolationException("constraint")}) {
            reset(deadLetter);

            boolean handled = handler().handleOne(wrapped(cause), record, consumer, container);

            assertThat(handled).as(cause.getClass().getSimpleName()).isTrue();
            verify(deadLetter).accept(eq(record), any());
        }
    }

    @Test
    @DisplayName("a transient failure (lock timeout, deadlock) is retried, not sent to the dead-letter topic")
    void transientError_isRetried() {
        boolean handled = handler().handleOne(wrapped(new CannotAcquireLockException("deadlock")), record, consumer, container);

        assertThat(handled).isFalse();
        verify(deadLetter, never()).accept(any(), any());
    }

    @Test
    @DisplayName("a transient failure goes to the dead-letter topic once the 6 retries are used up")
    void transientError_recoveredAfterRetries() {
        DefaultErrorHandler handler = handler();
        Exception failure = wrapped(new CannotAcquireLockException("deadlock"));

        for (int attempt = 1; attempt <= KafkaErrorHandlingConfig.MAX_RETRIES; attempt++) {
            assertThat(handler.handleOne(failure, record, consumer, container)).as("attempt %d", attempt).isFalse();
        }
        assertThat(handler.handleOne(failure, record, consumer, container)).isTrue();
        verify(deadLetter).accept(eq(record), any());
    }

    @Test
    @DisplayName("a database connection failure is retried without limit (never sent to the dead-letter topic)")
    void connectionFailure_neverRecovered() {
        DefaultErrorHandler handler = KafkaErrorHandlingConfig.errorHandler(deadLetter, KafkaErrorHandlingConfig.backOff(), TestMdc.propagation(), memberMetrics);
        handler.setBackOffFunction((r, e) -> KafkaErrorHandlingConfig.isConnectionFailure(e) ? new FixedBackOff(0L, FixedBackOff.UNLIMITED_ATTEMPTS) : null);
        Exception failure = wrapped(new CannotCreateTransactionException("db down", new CannotGetJdbcConnectionException("refused")));

        for (int attempt = 1; attempt <= 20; attempt++) {
            assertThat(handler.handleOne(failure, record, consumer, container)).isFalse();
        }
        verify(deadLetter, never()).accept(any(), any());
    }

    @Test
    @DisplayName("connection failures are recognised through the cause chain; other errors are not")
    void connectionFailureClassification() {
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(
                wrapped(new CannotCreateTransactionException("db down")))).isTrue();
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(
                wrapped(new RuntimeException(new CannotGetJdbcConnectionException("refused"))))).isTrue();
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(
                wrapped(new CannotAcquireLockException("deadlock")))).isFalse();
        assertThat(KafkaErrorHandlingConfig.connectionFailureBackOff().getMaxInterval())
                .isEqualTo(KafkaErrorHandlingConfig.CONNECTION_FAILURE_MAX_INTERVAL_MS);
    }

    @Test
    @DisplayName("stock command timeouts and a confirm lost to the expiry: bounded retries then the DLT, never a connection failure")
    void timeouts_areRetriedThenRecovered() {
        for (Exception cause : new Exception[]{
                new org.springframework.dao.PessimisticLockingFailureException("lock timeout",
                        new java.sql.SQLException("canceling statement due to lock timeout", "55P03")),
                new org.springframework.dao.QueryTimeoutException("statement timeout",
                        new java.sql.SQLException("canceling statement due to statement timeout", "57014")),
                new org.springframework.transaction.TransactionTimedOutException("deadline passed"),
                new org.springframework.orm.jpa.JpaSystemException(
                        new org.hibernate.TransactionException("transaction timeout expired")),
                // What Spring JDBC makes of 57014 on the outbox INSERT (StockCommandErrorClassificationIT).
                new org.springframework.dao.DataAccessResourceFailureException("outbox insert",
                        new java.sql.SQLException("canceling statement due to statement timeout", "57014")),
                new InvalidReservationStateException("lost to the expiry")}) {
            reset(deadLetter);
            DefaultErrorHandler handler = handler();
            Exception failure = wrapped(cause);
            String name = cause.getClass().getSimpleName();

            assertThat(KafkaErrorHandlingConfig.isConnectionFailure(failure)).as(name).isFalse();
            for (int attempt = 1; attempt <= KafkaErrorHandlingConfig.MAX_RETRIES; attempt++) {
                assertThat(handler.handleOne(failure, record, consumer, container)).as("%s attempt %d", name, attempt).isFalse();
            }
            verify(deadLetter, never()).accept(any(), any());
            assertThat(handler.handleOne(failure, record, consumer, container)).as(name).isTrue();
            verify(deadLetter).accept(eq(record), any());
        }
    }

    @Test
    @DisplayName("only a cancelled statement (57014) is taken out of the connection failures: 57P01 and 08006 stay")
    void resourceFailuresOtherThanQueryCancel_stayConnectionFailures() {
        for (String state : new String[]{"57P01", "08006", null}) {
            assertThat(KafkaErrorHandlingConfig.isConnectionFailure(wrapped(
                    new org.springframework.dao.DataAccessResourceFailureException("down",
                            new java.sql.SQLException("terminating connection", state))))).as("SQLState %s", state).isTrue();
        }
        // 57014 without any resource-failure exception was never one.
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(wrapped(
                new RuntimeException(new java.sql.SQLException("cancel", "57014"))))).isFalse();
    }

    @Test
    @DisplayName("a rollback or commit on a connection the pool has closed (no SQLState) is a connection failure; a passed deadline or a refused commit is not")
    void endedOnClosedConnection() {
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(wrapped(new org.springframework.orm.jpa.JpaSystemException(
                new org.hibernate.TransactionException("Unable to rollback against JDBC Connection",
                        new java.sql.SQLException("Connection is closed")))))).isTrue();
        for (org.hibernate.TransactionException other : new org.hibernate.TransactionException[]{
                new org.hibernate.TransactionException("transaction timeout expired"),
                new org.hibernate.TransactionException("Unable to commit against JDBC Connection",
                        new java.sql.SQLException("could not serialize access", "40001"))}) {
            assertThat(KafkaErrorHandlingConfig.isConnectionFailure(
                    wrapped(new org.springframework.orm.jpa.JpaSystemException(other)))).as(other.getMessage()).isFalse();
        }
    }

    @Test
    @DisplayName("SQLState class 08 is a connection failure without any Spring exception; with 57014 in the chain it is not")
    void brokenConnectionByState() {
        for (String state : new String[]{"08006", "08003", "08001"}) {
            assertThat(KafkaErrorHandlingConfig.isConnectionFailure(wrapped(new jakarta.persistence.PersistenceException(
                    new java.sql.SQLException("An I/O error occurred", state))))).as(state).isTrue();
        }
        java.sql.SQLException broken = new java.sql.SQLException("closed", "08003");
        broken.initCause(new java.sql.SQLException("cancel", "57014"));
        assertThat(KafkaErrorHandlingConfig.isConnectionFailure(wrapped(new RuntimeException(broken)))).isFalse();
        for (String state : new String[]{"23505", "40001", "00800", null}) {
            assertThat(KafkaErrorHandlingConfig.isConnectionFailure(wrapped(
                    new RuntimeException(new java.sql.SQLException("other", state))))).as(String.valueOf(state)).isFalse();
        }
    }

    @Test
    @DisplayName("dead-letter topics of the stock commands: 1 partition, replicas from the property")
    void stockCommandDeadLetterTopics() {
        KafkaErrorHandlingConfig config = new KafkaErrorHandlingConfig();

        for (org.apache.kafka.clients.admin.NewTopic topic : java.util.List.of(config.reserveStockDeadLetterTopic(3),
                config.confirmStockReservationDeadLetterTopic(3), config.releaseStockReservationDeadLetterTopic(3))) {
            assertThat(topic.numPartitions()).as(topic.name()).isEqualTo(1);
            assertThat(topic.replicationFactor()).as(topic.name()).isEqualTo((short) 3);
        }
        assertThat(config.reserveStockDeadLetterTopic(1).name()).isEqualTo("ReserveStock.DLT");
        assertThat(config.confirmStockReservationDeadLetterTopic(1).name()).isEqualTo("ConfirmStockReservation.DLT");
        assertThat(config.releaseStockReservationDeadLetterTopic(1).name()).isEqualTo("ReleaseStockReservation.DLT");
    }

    @Test
    @DisplayName("backoff: 6 retries, 1 s doubling up to 10 s")
    void backOffSettings() {
        ExponentialBackOffWithMaxRetries backOff = KafkaErrorHandlingConfig.backOff();

        assertThat(backOff.getMaxRetries()).isEqualTo(6);
        assertThat(backOff.getInitialInterval()).isEqualTo(1_000L);
        assertThat(backOff.getMultiplier()).isEqualTo(2.0);
        assertThat(backOff.getMaxInterval()).isEqualTo(10_000L);
    }

    @Test
    @DisplayName("the DLT recoverer logs under the header's requestId and clears the MDC afterwards")
    void deadLetterCarriesHeaderRequestId() {
        ConsumerRecord<String, String> withHeader = new ConsumerRecord<>("ProductUpdated", 0, 43L, "key", "value");
        withHeader.headers().add(com.dotran.oms.core.logging.MdcPropagation.HEADER, TestMdc.header("{\"requestId\":\"web-abc\"}"));
        java.util.concurrent.atomic.AtomicReference<String> seen = new java.util.concurrent.atomic.AtomicReference<>();
        org.mockito.Mockito.doAnswer(inv -> {
            seen.set(org.slf4j.MDC.get("requestId"));
            return null;
        }).when(deadLetter).accept(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());

        handler().handleOne(wrapped(new InvalidCatalogEventException("bad event")), withHeader, consumer, container);

        assertThat(seen.get()).isEqualTo("web-abc");
        assertThat(org.slf4j.MDC.getCopyOfContextMap()).isNullOrEmpty();
    }

    @org.junit.jupiter.api.AfterEach
    void clearMdc() {
        org.slf4j.MDC.clear();
    }
}
