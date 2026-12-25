package com.dotran.oms.inventory.infrastructure.metrics;

import com.dotran.oms.inventory.application.metrics.AvailabilityMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** {@link AvailabilityMetrics} on Micrometer. Reads 0 before the first refusal; no tag. */
@Component
public class MicrometerAvailabilityMetrics implements AvailabilityMetrics {

    static final String REFUSED = "inventory.availability.refused";

    private final Counter refused;

    public MicrometerAvailabilityMetrics(MeterRegistry registry) {
        this.refused = Counter.builder(REFUSED)
                .description("Cart reads refused with 503 AVAILABILITY_BUSY: too many at once").register(registry);
    }

    @Override
    public void refused() {
        refused.increment();
    }
}
