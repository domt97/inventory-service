package com.dotran.oms.inventory.infrastructure.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MicrometerAvailabilityMetrics")
class MicrometerAvailabilityMetricsTest {

    @Test
    @DisplayName("inventory.availability.refused: 0 from the start, no tag")
    void counts() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerAvailabilityMetrics metrics = new MicrometerAvailabilityMetrics(registry);
        assertThat(registry.get("inventory.availability.refused").counter().count()).isZero();
        metrics.refused();
        assertThat(registry.get("inventory.availability.refused").counter().count()).isEqualTo(1);
        assertThat(registry.getMeters()).singleElement().satisfies(m -> assertThat(m.getId().getTags()).isEmpty());
    }
}
