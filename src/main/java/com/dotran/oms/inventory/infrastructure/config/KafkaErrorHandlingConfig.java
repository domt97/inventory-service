package com.dotran.oms.inventory.infrastructure.config;

import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.inventory.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.inventory.infrastructure.message.KafkaMdc;
import com.dotran.oms.inventory.domain.exception.CatalogOwnershipMismatchException;
import com.dotran.oms.inventory.domain.exception.InvalidCatalogEventException;
import com.dotran.oms.inventory.domain.exception.InvalidMemberSnapshotException;
import com.dotran.oms.inventory.domain.exception.InvalidStockCommandException;
import com.dotran.oms.inventory.domain.exception.MemberSnapshotMismatchException;
import com.dotran.oms.inventory.domain.exception.StockCommandOwnershipMismatchException;
import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.ConsumerRecordRecoverer;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.kafka.support.LoggingProducerListener;
import org.springframework.kafka.support.ProducerListener;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.ExponentialBackOff;

import java.sql.SQLException;

/**
 * Error handling for every Kafka listener (Boot wires a single CommonErrorHandler bean into the listener container
 * factory). Contract errors go to {@code <topic>.DLT} at once. Database connection failures are retried without limit
 * (backoff up to 1 min), so an outage does not dead-letter catalog events or stock commands. Other failures (also the
 * timeouts of a stock command, oms-workspace flows/order-stock-reservation.md) are retried 6 times with backoff, then
 * sent to the DLT. If publishing to the DLT fails, the record is retried, not lost.
 * <p>
 * One exception, for the topic {@code MerchantMemberChanged} only: a timeout or deadlock
 * ({@link MemberFailureKind#TRANSIENT}) is also retried without limit, because a dead-lettered snapshot can be a
 * revocation that never applies. A one-row upsert has no input that times out every time. The listener runs one thread,
 * so meanwhile the other member updates of this instance wait; {@link MemberSnapshotRetryListener} makes that visible.
 */
@Configuration
@Slf4j
public class KafkaErrorHandlingConfig {

    static final String DLT_SUFFIX = ".DLT";
    static final int MAX_RETRIES = 6;
    static final long CONNECTION_FAILURE_MAX_INTERVAL_MS = 60_000L;
    private static final String QUERY_CANCELED = "57014";
    /** Class 08 of the SQL standard: the connection failed. */
    private static final String CONNECTION_EXCEPTION_CLASS = "08";

    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaOperations<?, ?> kafkaTemplate, MdcPropagation mdcPropagation,
                                                 MemberProjectionMetrics memberMetrics) {
        DeadLetterPublishingRecoverer deadLetter = new DeadLetterPublishingRecoverer(kafkaTemplate,
                // partition -1: let Kafka pick one, the DLT may have fewer partitions than the source topic
                (record, exception) -> new TopicPartition(record.topic() + DLT_SUFFIX, -1));
        return errorHandler(deadLetter, backOff(), mdcPropagation, memberMetrics);
    }

    /**
     * Replaces Boot's default, which logs the first 100 characters of a record whose send fails: the only records sent
     * here are dead letters, and a membership snapshot holds a user id.
     */
    @Bean
    public ProducerListener<Object, Object> kafkaProducerListener() {
        LoggingProducerListener<Object, Object> listener = new LoggingProducerListener<>();
        listener.setIncludeContents(false);
        return listener;
    }

    static DefaultErrorHandler errorHandler(ConsumerRecordRecoverer deadLetter, ExponentialBackOffWithMaxRetries backOff,
                                            MdcPropagation mdcPropagation, MemberProjectionMetrics memberMetrics) {
        ConsumerRecordRecoverer recoverer = (record, exception) -> {
            // Runs on the listener thread after the listener's own scope closed: reopen it for the DLT line.
            try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
                log.error("Sending {} record key={} partition={} offset={} to {}{}: {}", record.topic(),
                        // The key is caller-chosen text, like the message.
                        record.key() == null ? null : LogSanitizer.escape(String.valueOf(record.key())),
                        record.partition(), record.offset(), record.topic(), DLT_SUFFIX,
                        LogSanitizer.escape(exception.getMessage()), exception);
                deadLetter.accept(record, exception);
            }
        };
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer, backOff);
        handler.setBackOffFunction(KafkaErrorHandlingConfig::backOffFor);
        handler.setRetryListeners(new MemberSnapshotRetryListener(memberMetrics, mdcPropagation));
        handler.addNotRetryableExceptions(
                JsonProcessingException.class,
                InvalidCatalogEventException.class,
                CatalogOwnershipMismatchException.class,
                InvalidStockCommandException.class,
                StockCommandOwnershipMismatchException.class,
                // Thrown by the MerchantMemberChanged code only.
                InvalidMemberSnapshotException.class,
                MemberSnapshotMismatchException.class,
                DataIntegrityViolationException.class);
        return handler;
    }

    /** The unlimited backoff of a failure that only waiting can fix, or null for the default (6 retries, then the DLT). */
    static BackOff backOffFor(ConsumerRecord<?, ?> record, Exception exception) {
        if (isConnectionFailure(exception)
                || isMemberSnapshot(record) && MemberFailureKind.of(exception) == MemberFailureKind.TRANSIENT) {
            return connectionFailureBackOff();
        }
        return null;
    }

    static boolean isMemberSnapshot(ConsumerRecord<?, ?> record) {
        return MerchantMemberListenerConfig.TOPIC.equals(record.topic());
    }

    /**
     * The database is unreachable: waiting is the only fix, so retry until it is back. A cancelled statement
     * (SQLState 57014: statement_timeout or a JDBC query timeout) is never one, although Spring JDBC translates the
     * whole SQLState class 57 to DataAccessResourceFailureException (seen on the outbox INSERT, which is plain JDBC):
     * a timeout gets the bounded retries.
     * <p>A connection that broke during a statement (SQLState class 08, also from the pool's {@code socketTimeout}) is one
     * by its state: Spring translates it for repositories and {@code JdbcTemplate}, not for a call on the
     * {@code EntityManager} itself ({@code TransactionTimeoutRepository.applyLocal}, the first statement of every stock
     * command) nor at the commit. A repeated commit is safe: every listener is idempotent.
     * <p>After such a failure the pool has already closed the connection, so the rollback fails too, and its exception
     * replaces the first one: see {@link #endedOnClosedConnection}.
     */
    static boolean isConnectionFailure(Throwable exception) {
        boolean connectionFailure = false;
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && QUERY_CANCELED.equals(sql.getSQLState())) {
                return false;
            }
            if (cause instanceof DataAccessResourceFailureException
                    || cause instanceof TransientDataAccessResourceException
                    || cause instanceof CannotCreateTransactionException
                    || cause instanceof SQLException broken && broken.getSQLState() != null
                            && broken.getSQLState().startsWith(CONNECTION_EXCEPTION_CLASS)
                    || endedOnClosedConnection(cause)) {
                connectionFailure = true;
            }
        }
        return connectionFailure;
    }

    /**
     * Hibernate could not commit or roll back because the pool had closed the connection: Hikari's "Connection is closed" has
     * no SQLState, while every answer of the server has one. A passed deadline is the same Hibernate exception without a cause.
     * The first failure is then only in Spring's log line "Application exception overridden by rollback exception": look there
     * when a record keeps being retried (the pool also closes a connection by itself after some errors).
     */
    private static boolean endedOnClosedConnection(Throwable exception) {
        return exception instanceof org.hibernate.TransactionException
                && exception.getCause() instanceof SQLException sql && sql.getSQLState() == null;
    }

    static ExponentialBackOff connectionFailureBackOff() {
        ExponentialBackOff backOff = new ExponentialBackOff(1_000L, 2.0);
        backOff.setMaxInterval(CONNECTION_FAILURE_MAX_INTERVAL_MS);
        return backOff;
    }

    static ExponentialBackOffWithMaxRetries backOff() {
        // 1 + 2 + 4 + 8 + 10 + 10 s ≈ 35 s, well under max.poll.interval.ms (300 s)
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(MAX_RETRIES);
        backOff.setInitialInterval(1_000L);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(10_000L);
        return backOff;
    }

    @Bean
    public NewTopic productCreatedDeadLetterTopic(@Value("${app.kafka.dlt-replicas:1}") int replicas) {
        return TopicBuilder.name("ProductCreated" + DLT_SUFFIX).partitions(1).replicas(replicas).build();
    }

    @Bean
    public NewTopic productUpdatedDeadLetterTopic(@Value("${app.kafka.dlt-replicas:1}") int replicas) {
        return TopicBuilder.name("ProductUpdated" + DLT_SUFFIX).partitions(1).replicas(replicas).build();
    }

    @Bean
    public NewTopic reserveStockDeadLetterTopic(@Value("${app.kafka.dlt-replicas:1}") int replicas) {
        return TopicBuilder.name("ReserveStock" + DLT_SUFFIX).partitions(1).replicas(replicas).build();
    }

    @Bean
    public NewTopic confirmStockReservationDeadLetterTopic(@Value("${app.kafka.dlt-replicas:1}") int replicas) {
        return TopicBuilder.name("ConfirmStockReservation" + DLT_SUFFIX).partitions(1).replicas(replicas).build();
    }

    @Bean
    public NewTopic releaseStockReservationDeadLetterTopic(@Value("${app.kafka.dlt-replicas:1}") int replicas) {
        return TopicBuilder.name("ReleaseStockReservation" + DLT_SUFFIX).partitions(1).replicas(replicas).build();
    }
}
