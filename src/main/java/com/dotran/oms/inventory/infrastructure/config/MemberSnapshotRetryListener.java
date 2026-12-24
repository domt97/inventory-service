package com.dotran.oms.inventory.infrastructure.config;

import com.dotran.oms.core.logging.LogSanitizer;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.inventory.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.inventory.infrastructure.message.KafkaMdc;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.RetryListener;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Makes a failing {@code MerchantMemberChanged} record visible, because while it waits a removed member keeps access.
 * Spring calls {@link #failedDelivery} for every failed attempt, also when the record is dead-lettered at once, and then
 * {@link #recovered} or {@link #recoveryFailed} when the retries are used up. Other topics: nothing.
 * <p>
 * The lines name exception classes and SQL states, never a message: a message could carry the member's user id.
 */
@RequiredArgsConstructor
@Slf4j
class MemberSnapshotRetryListener implements RetryListener {

    private static final int MAX_CAUSES = 10;

    private final MemberProjectionMetrics metrics;
    private final MdcPropagation mdcPropagation;

    @Override
    public void failedDelivery(ConsumerRecord<?, ?> record, Exception exception, int attempt) {
        if (!KafkaErrorHandlingConfig.isMemberSnapshot(record)) {
            return;
        }
        MemberFailureKind kind = MemberFailureKind.of(exception);
        metrics.failed(kind.name());
        try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
            log.warn("{} record key={} partition={} offset={} failed (attempt {}, {}): {}", record.topic(), key(record),
                    record.partition(), record.offset(), attempt, kind, describe(exception));
        }
    }

    /** The record is in the dead-letter topic; the recoverer already logged it as an ERROR. */
    @Override
    public void recovered(ConsumerRecord<?, ?> record, Exception exception) {
        if (KafkaErrorHandlingConfig.isMemberSnapshot(record)) {
            metrics.deadLettered();
        }
    }

    /**
     * The dead-letter publish failed: the record is delivered again and its partition waits. Not counted here: every
     * delivery of it already counts as a failed attempt.
     */
    @Override
    public void recoveryFailed(ConsumerRecord<?, ?> record, Exception original, Exception failure) {
        if (!KafkaErrorHandlingConfig.isMemberSnapshot(record)) {
            return;
        }
        try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
            log.warn("{} record key={} partition={} offset={} not sent to the dead-letter topic, will be retried: {}",
                    record.topic(), key(record), record.partition(), record.offset(), describe(failure));
        }
    }

    /** The key is caller-chosen text until the mapping checked it. */
    private static String key(ConsumerRecord<?, ?> record) {
        return record.key() == null ? null : LogSanitizer.escape(String.valueOf(record.key()));
    }

    /** The cause chain as class names and SQL states. */
    static String describe(Throwable exception) {
        List<String> parts = new ArrayList<>();
        for (Throwable cause = exception; cause != null && parts.size() < MAX_CAUSES; cause = cause.getCause()) {
            String part = cause.getClass().getSimpleName();
            if (cause instanceof SQLException sql && sql.getSQLState() != null) {
                part += "(" + sql.getSQLState() + ")";
            }
            parts.add(part);
        }
        return String.join(" <- ", parts);
    }
}
