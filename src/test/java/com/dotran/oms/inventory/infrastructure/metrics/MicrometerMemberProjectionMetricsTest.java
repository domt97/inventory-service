package com.dotran.oms.inventory.infrastructure.metrics;

import com.dotran.oms.inventory.infrastructure.config.MemberFailureKind;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MicrometerMemberProjectionMetrics")
class MicrometerMemberProjectionMetricsTest {

    private static final String P = "inventory.access.projection.";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MicrometerMemberProjectionMetrics metrics = new MicrometerMemberProjectionMetrics(registry);

    private double count(String name) {
        return registry.get(P + name).counter().count();
    }

    private double failed(MemberFailureKind kind) {
        return registry.get(P + "failed").tag("kind", kind.name()).counter().count();
    }

    @Test
    @DisplayName("every counter exists and reads 0 before its first event")
    void registeredAtStart() {
        assertThat(count("applied")).isZero();
        assertThat(count("skipped")).isZero();
        assertThat(count("dead_lettered")).isZero();
        for (MemberFailureKind kind : MemberFailureKind.values()) {
            assertThat(failed(kind)).as(kind.name()).isZero();
        }
        assertThat(registry.getMeters()).hasSize(6);
    }

    @Test
    @DisplayName("each event counts once in its own counter; the only tag is the failure kind")
    void counts() {
        metrics.applied();
        metrics.skipped();
        metrics.skipped();
        metrics.failed("TRANSIENT");
        metrics.failed("TRANSIENT");
        metrics.failed("OTHER");
        metrics.deadLettered();

        assertThat(count("applied")).isEqualTo(1);
        assertThat(count("skipped")).isEqualTo(2);
        assertThat(count("dead_lettered")).isEqualTo(1);
        assertThat(failed(MemberFailureKind.TRANSIENT)).isEqualTo(2);
        assertThat(failed(MemberFailureKind.OTHER)).isEqualTo(1);
        assertThat(failed(MemberFailureKind.CONNECTION)).isZero();
        assertThat(registry.getMeters()).hasSize(6).allSatisfy(meter ->
                assertThat(meter.getId().getTags()).allMatch(tag -> tag.getKey().equals("kind")));
    }
}
