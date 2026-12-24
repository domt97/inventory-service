package com.dotran.oms.inventory.infrastructure.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.dotran.oms.inventory.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.inventory.domain.exception.InvalidMemberSnapshotException;
import com.dotran.oms.inventory.domain.exception.MemberSnapshotMismatchException;
import com.dotran.oms.inventory.support.TestMdc;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.orm.jpa.JpaSystemException;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.transaction.TransactionTimedOutException;

import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

/** The one exception of the shared Kafka error handler: a timeout on MerchantMemberChanged never reaches the DLT. */
@ExtendWith(MockitoExtension.class)
@DisplayName("KafkaErrorHandlingConfig: MerchantMemberChanged")
class MemberSnapshotErrorHandlingTest {

    private static final String MEMBERS = "MerchantMemberChanged";
    private static final String COMMAND = "ReserveStock";

    @Mock private ConsumerRecordRecoverer deadLetter;
    @Mock private MemberProjectionMetrics metrics;
    @Mock private Consumer<String, String> consumer;
    @Mock private MessageListenerContainer container; // not running: the handler does not sleep the back-off

    private final Logger log = (Logger) LoggerFactory.getLogger(MemberSnapshotRetryListener.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    @BeforeEach
    void attach() {
        logs.start();
        log.addAppender(logs);
    }

    @AfterEach
    void detach() {
        log.detachAppender(logs);
    }

    private DefaultErrorHandler handler() {
        ExponentialBackOffWithMaxRetries backOff = KafkaErrorHandlingConfig.backOff();
        backOff.setInitialInterval(1L);
        backOff.setMaxInterval(1L);
        return KafkaErrorHandlingConfig.errorHandler(deadLetter, backOff, TestMdc.propagation(), metrics);
    }

    private static ConsumerRecord<String, String> record(String topic) {
        return new ConsumerRecord<>(topic, 0, 9L, "k", "{}");
    }

    private static Exception wrapped(Exception cause) {
        return new ListenerExecutionFailedException("listener failed", cause);
    }

    /** Every form a timeout or deadlock of the snapshot transaction takes (plain JDBC and Hibernate). */
    private static Map<String, Exception> timeouts() {
        Map<String, Exception> all = new LinkedHashMap<>();
        // What Spring makes of a lock timeout on plain JDBC (MemberProjectionSqlIT).
        all.put("55P03 JDBC", new UncategorizedSQLException("upsert", "INSERT", new SQLException("lock", "55P03")));
        all.put("55P03 Hibernate", new PessimisticLockingFailureException("lock", new SQLException("lock", "55P03")));
        all.put("40P01", new PessimisticLockingFailureException("deadlock", new SQLException("deadlock", "40P01")));
        all.put("57014 JDBC", new DataAccessResourceFailureException("cancel", new SQLException("cancel", "57014")));
        all.put("57014 Hibernate", new QueryTimeoutException("cancel", new SQLException("cancel", "57014")));
        all.put("deadline JDBC", new TransactionTimedOutException("deadline passed"));
        all.put("deadline Hibernate", new JpaSystemException(new org.hibernate.TransactionException("expired")));
        return all;
    }

    /** One delivery as the container makes it: true when the record was recovered, false when it is delivered again. */
    private boolean deliver(DefaultErrorHandler handler, ConsumerRecord<String, String> record, Exception failure) {
        try {
            handler.handleRemaining(failure, List.of(record), consumer, container);
            return true;
        } catch (org.springframework.kafka.KafkaException e) {
            assertThat(e).hasMessageContaining("Seek to current");
            return false;
        }
    }

    @Test
    @DisplayName("a timeout or deadlock on MerchantMemberChanged is retried without limit, each attempt counted")
    void timeoutsNeverDeadLettered() {
        timeouts().forEach((name, cause) -> {
            reset(metrics);
            DefaultErrorHandler handler = handler();
            for (int attempt = 1; attempt <= 20; attempt++) {
                assertThat(deliver(handler, record(MEMBERS), wrapped(cause))).as("%s attempt %d", name, attempt).isFalse();
            }
            verify(metrics, times(20)).failed("TRANSIENT");
            verifyNoMoreInteractions(metrics);
        });
        verifyNoInteractions(deadLetter);
        assertThat(KafkaErrorHandlingConfig.backOffFor(record(MEMBERS), wrapped(timeouts().get("55P03 JDBC"))))
                .isInstanceOfSatisfying(org.springframework.util.backoff.ExponentialBackOff.class, backOff ->
                        assertThat(backOff.getMaxInterval()).isEqualTo(60_000L));
    }

    @Test
    @DisplayName("the same failures on a stock command: still 6 retries, then the DLT; nothing counted, no extra line")
    void otherTopicsUnchanged() {
        timeouts().forEach((name, cause) -> {
            reset(deadLetter);
            DefaultErrorHandler handler = handler();
            for (int attempt = 1; attempt <= 6; attempt++) {
                assertThat(deliver(handler, record(COMMAND), wrapped(cause))).as("%s attempt %d", name, attempt).isFalse();
            }
            verify(deadLetter, never()).accept(any(), any());
            assertThat(deliver(handler, record(COMMAND), wrapped(cause))).as(name).isTrue();
            verify(deadLetter).accept(any(), any());
        });
        doThrow(new IllegalStateException("broker down")).when(deadLetter).accept(any(), any());
        assertThat(deliver(handler(), record(COMMAND), wrapped(new DataIntegrityViolationException("x")))).isFalse();
        verifyNoInteractions(metrics);
        assertThat(logs.list).isEmpty();
    }

    @Test
    @DisplayName("poison (bad shape, mismatch, constraint): the DLT at once; one failed attempt and one dead letter counted")
    void poisonDeadLetteredAtOnce() {
        for (Exception cause : new Exception[]{
                new InvalidMemberSnapshotException("role unknown"),
                new MemberSnapshotMismatchException(),
                new DuplicateKeyException("uk_merchant_member_access_user_merchant", new SQLException("dup", "23505"))}) {
            reset(deadLetter, metrics);
            String name = cause.getClass().getSimpleName();

            assertThat(deliver(handler(), record(MEMBERS), wrapped(cause))).as(name).isTrue();

            verify(deadLetter).accept(any(), any());
            verify(metrics).failed("OTHER");
            verify(metrics).deadLettered();
            verifyNoMoreInteractions(metrics);
        }
    }

    @Test
    @DisplayName("any other failure keeps the 6 retries: 7 counted attempts, then the DLT counted once")
    void otherFailureBounded() {
        DefaultErrorHandler handler = handler();
        Exception failure = wrapped(new IllegalStateException("row vanished"));
        for (int attempt = 1; attempt <= 6; attempt++) {
            assertThat(deliver(handler, record(MEMBERS), failure)).isFalse();
        }
        verify(metrics, never()).deadLettered();
        assertThat(deliver(handler, record(MEMBERS), failure)).isTrue();
        verify(metrics, times(7)).failed("OTHER");
        verify(metrics).deadLettered();
        verifyNoMoreInteractions(metrics);
    }

    @Test
    @DisplayName("the DLT publish fails: the record is delivered again, a WARN; the attempt counted once, no dead letter")
    void deadLetterPublishFails() {
        doThrow(new IllegalStateException("kc-user-1")).when(deadLetter).accept(any(), any());

        assertThat(deliver(handler(), record(MEMBERS), wrapped(new InvalidMemberSnapshotException("role unknown"))))
                .isFalse();

        verify(metrics).failed("OTHER");
        verifyNoMoreInteractions(metrics);
        assertThat(logs.list).hasSize(2).last().satisfies(line -> {
            assertThat(line.getLevel()).isEqualTo(Level.WARN);
            assertThat(line.getFormattedMessage()).contains("not sent to the dead-letter topic")
                    .contains("IllegalStateException").doesNotContain("kc-user-1");
        });
    }

    @Test
    @DisplayName("a failed attempt logs one WARN: kind, SQL state, escaped key, the record's MDC; no message text")
    void failedAttemptLine() {
        MemberSnapshotRetryListener listener = new MemberSnapshotRetryListener(metrics, TestMdc.propagation());
        listener.failedDelivery(new ConsumerRecord<>(MEMBERS, 0, 9L, "a\nforged line", "{}"),
                wrapped(new UncategorizedSQLException("kc-user-1", "kc-user-1", new SQLException("kc-user-1", "55P03"))), 2);
        listener.failedDelivery(record(MEMBERS), wrapped(new CannotCreateTransactionException("down")), 1);

        verify(metrics).failed(eq("TRANSIENT"));
        verify(metrics).failed(eq("CONNECTION"));
        assertThat(logs.list).hasSize(2);
        String line = logs.list.get(0).getFormattedMessage();
        assertThat(line).contains("attempt 2").contains("TRANSIENT").contains("SQLException(55P03)")
                .doesNotContain("\n").doesNotContain("kc-user-1");
        assertThat(logs.list.get(0).getThrowableProxy()).isNull();
        assertThat(logs.list.get(0).getMDCPropertyMap()).containsEntry("kafkaTopic", MEMBERS).containsKey("requestId");
    }

    @Test
    @DisplayName("kinds: a cancelled statement is TRANSIENT and not CONNECTION; an unreachable database is CONNECTION")
    void kinds() {
        timeouts().forEach((name, cause) ->
                assertThat(MemberFailureKind.of(wrapped(cause))).as(name).isEqualTo(MemberFailureKind.TRANSIENT));
        assertThat(MemberFailureKind.of(wrapped(new CannotCreateTransactionException("down"))))
                .isEqualTo(MemberFailureKind.CONNECTION);
        assertThat(MemberFailureKind.of(wrapped(new DataAccessResourceFailureException("down",
                new SQLException("terminating connection", "57P01"))))).isEqualTo(MemberFailureKind.CONNECTION);
        assertThat(MemberFailureKind.of(new SQLException("no state"))).isEqualTo(MemberFailureKind.OTHER);
        assertThat(MemberFailureKind.of(new IllegalStateException("x"))).isEqualTo(MemberFailureKind.OTHER);
    }
}
