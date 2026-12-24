package com.dotran.oms.inventory.infrastructure.metrics;

import com.dotran.oms.inventory.application.metrics.MemberProjectionMetrics;
import com.dotran.oms.inventory.infrastructure.config.MemberFailureKind;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * {@link MemberProjectionMetrics} on Micrometer. Every counter is registered at the start, so each one reads 0 before
 * its first event. The only tag is the failure kind: never an id.
 */
@Component
public class MicrometerMemberProjectionMetrics implements MemberProjectionMetrics {

    static final String PREFIX = "inventory.access.projection.";

    private final MeterRegistry registry;
    private final Counter applied;
    private final Counter skipped;
    private final Counter deadLettered;

    public MicrometerMemberProjectionMetrics(MeterRegistry registry) {
        this.registry = registry;
        this.applied = Counter.builder(PREFIX + "applied").description("Membership snapshots stored")
                .register(registry);
        this.skipped = Counter.builder(PREFIX + "skipped").description("Membership snapshots already stored or older")
                .register(registry);
        this.deadLettered = Counter.builder(PREFIX + "dead_lettered")
                .description("MerchantMemberChanged records sent to the dead-letter topic").register(registry);
        for (MemberFailureKind kind : MemberFailureKind.values()) {
            failedCounter(kind.name());
        }
    }

    @Override
    public void applied() {
        applied.increment();
    }

    @Override
    public void skipped() {
        skipped.increment();
    }

    @Override
    public void failed(String kind) {
        failedCounter(kind).increment();
    }

    @Override
    public void deadLettered() {
        deadLettered.increment();
    }

    /** Registering the same name and tag again returns the existing counter. */
    private Counter failedCounter(String kind) {
        return Counter.builder(PREFIX + "failed").tag("kind", kind)
                .description("Failed attempts of MerchantMemberChanged records")
                .register(registry);
    }
}
