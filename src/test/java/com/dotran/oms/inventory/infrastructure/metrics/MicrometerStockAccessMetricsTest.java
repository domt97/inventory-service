package com.dotran.oms.inventory.infrastructure.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MicrometerStockAccessMetrics")
class MicrometerStockAccessMetricsTest {

    @Test
    @DisplayName("inventory.access.denied{reason}: both reasons read 0 from the start; the reason is the only tag")
    void counts() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MicrometerStockAccessMetrics metrics = new MicrometerStockAccessMetrics(registry);
        assertThat(registry.get("inventory.access.denied").counters()).hasSize(2).allMatch(c -> c.count() == 0);

        metrics.notFound();
        metrics.notFound();
        metrics.forbidden();

        assertThat(registry.get("inventory.access.denied").tag("reason", "NOT_FOUND").counter().count()).isEqualTo(2);
        assertThat(registry.get("inventory.access.denied").tag("reason", "FORBIDDEN").counter().count()).isEqualTo(1);
        assertThat(registry.getMeters()).allSatisfy(m -> assertThat(m.getId().getTags()).hasSize(1));
    }
}
