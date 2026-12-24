package com.dotran.oms.inventory.infrastructure.metrics;

import com.dotran.oms.inventory.application.metrics.StockAccessMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/** {@link StockAccessMetrics} on Micrometer. Both counters read 0 before the first refusal; the only tag is the reason. */
@Component
public class MicrometerStockAccessMetrics implements StockAccessMetrics {

    static final String DENIED = "inventory.access.denied";

    private final Counter notFound;
    private final Counter forbidden;

    public MicrometerStockAccessMetrics(MeterRegistry registry) {
        this.notFound = denied(registry, "NOT_FOUND");
        this.forbidden = denied(registry, "FORBIDDEN");
    }

    private static Counter denied(MeterRegistry registry, String reason) {
        return Counter.builder(DENIED).tag("reason", reason)
                .description("Calls refused: the caller's membership does not allow them").register(registry);
    }

    @Override
    public void notFound() {
        notFound.increment();
    }

    @Override
    public void forbidden() {
        forbidden.increment();
    }
}
