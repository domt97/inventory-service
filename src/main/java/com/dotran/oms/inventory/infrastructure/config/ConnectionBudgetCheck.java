package com.dotran.oms.inventory.infrastructure.config;

import com.dotran.oms.inventory.application.config.AvailabilityProperties;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Says at startup when the database pool is too small for what this instance may run at once; the numbers can come from
 * environment variables, so a test of application.yaml alone does not see them. A WARN and never a refused start: whoever
 * raises the concurrency in an emergency must not be stopped.
 */
@Slf4j
@Component
public class ConnectionBudgetCheck {

    /** 2 catalog listeners, the members listener and the expiry sweep: one connection each. */
    static final int OTHER_BACKGROUND_WORK = 4;
    /** Left for the sellers, the storefront's stock read and the health check. */
    static final int REST = 3;

    private final int pool;
    private final int concurrency;
    private final int permits;

    public ConnectionBudgetCheck(@Value("${spring.datasource.hikari.maximum-pool-size}") int pool,
                                 @Value("${app.kafka.stock-commands.concurrency:1}") int concurrency,
                                 AvailabilityProperties availability) {
        this.pool = pool;
        this.concurrency = concurrency;
        this.permits = availability.getPermits();
    }

    /** Reserve, confirm and release each run {@code concurrency} listener threads. */
    static int needed(int concurrency, int permits) {
        return 3 * concurrency + OTHER_BACKGROUND_WORK + permits + REST;
    }

    @PostConstruct
    void check() {
        int needed = needed(concurrency, permits);
        if (needed > pool) {
            log.warn("Database pool too small: {} connections, but {} may be needed (3 x {} stock command threads + {} other "
                    + "background work + {} availability permits + {} for REST)", pool, needed, concurrency,
                    OTHER_BACKGROUND_WORK, permits, REST);
        }
    }
}
