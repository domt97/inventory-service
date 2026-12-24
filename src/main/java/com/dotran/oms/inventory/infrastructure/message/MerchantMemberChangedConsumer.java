package com.dotran.oms.inventory.infrastructure.message;

import com.dotran.oms.core.logging.MdcKeys;
import com.dotran.oms.core.logging.MdcPropagation;
import com.dotran.oms.core.logging.MdcScope;
import com.dotran.oms.inventory.application.command.MemberSnapshotCmd;
import com.dotran.oms.inventory.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.inventory.application.usecase.access.ApplyMemberSnapshotUseCase;
import com.dotran.oms.inventory.application.usecase.access.ApplyMemberSnapshotUseCase.Outcome;
import com.dotran.oms.inventory.domain.exception.InvalidMemberSnapshotException;
import com.dotran.oms.inventory.infrastructure.message.dto.MerchantMemberChangedMessage;
import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonProcessingException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * stores-service's membership snapshots (ADR 0008), keyed by memberId, into the local copy
 * {@code merchant_member_access}. Only maps and calls the use case, which is idempotent by version. On by default;
 * {@code app.kafka.merchant-members.enabled=false} freezes the copy (a startup WARN says so). Poll sizing: see
 * app.kafka.merchant-members in application.yaml.
 * <p>
 * The member's user id is never put in the MDC, a log line or an exception: oms-core's {@code userId} key means the
 * signed-in actor, and here the user is the subject of the event.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class MerchantMemberChangedConsumer {

    /** MDC key of the member (oms-core MdcKeys has none). */
    static final String MEMBER_ID = "memberId";

    private final OutboxPayloadDecoder payloadDecoder;
    private final ApplyMemberSnapshotUseCase useCase;
    private final MemberProjectionMetrics metrics;
    private final MdcPropagation mdcPropagation;

    @KafkaListener(
            // A literal, like the other listeners: oms-workspace scripts/extract_facts.py reads it from the source.
            topics = "MerchantMemberChanged",
            groupId = "inventory-merchant-member-changed",
            autoStartup = "${app.kafka.merchant-members.enabled:true}",
            // Few records per poll: see app.kafka.merchant-members in application.yaml.
            properties = "max.poll.records=5"
    )
    public void consume(ConsumerRecord<String, String> record) {
        try (MdcScope mdc = KafkaMdc.open(record, mdcPropagation)) {
            if (record.value() == null) {
                log.warn("MerchantMemberChanged record without a value (tombstone); ignored");
                return;
            }
            MemberSnapshotCmd cmd = MerchantMemberMapping.toCmd(record.key(), decode(record.value()));
            mdc.put(MdcKeys.EVENT_ID, cmd.eventId().getValue())
                    .put(MdcKeys.MERCHANT_ID, cmd.merchantId().getValue())
                    .put(MEMBER_ID, cmd.memberId());

            Outcome outcome = useCase.apply(cmd);

            // Counted only here, after the use case's transaction committed.
            if (outcome == Outcome.APPLIED) {
                metrics.applied();
            } else {
                metrics.skipped();
            }
            log.info("MerchantMemberChanged {}: memberId={} version={} active={}",
                    outcome == Outcome.APPLIED ? "applied" : "skipped", cmd.memberId(), cmd.version(), cmd.active());
        }
    }

    /**
     * Jackson quotes the payload in its message, and Spring Kafka logs the exceptions of a listener itself: so the
     * parse error is replaced by one that names its class and position only, without a cause.
     */
    private MerchantMemberChangedMessage decode(String value) {
        try {
            return payloadDecoder.decode(value, MerchantMemberChangedMessage.class);
        } catch (JsonProcessingException e) {
            JsonLocation at = e.getLocation();
            throw new InvalidMemberSnapshotException("payload is not a JSON object: " + e.getClass().getSimpleName()
                    + (at == null ? "" : " at line " + at.getLineNr() + " column " + at.getColumnNr()));
        }
    }
}
