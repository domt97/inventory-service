package com.dotran.oms.inventory.infrastructure.config;

import com.dotran.oms.inventory.application.config.AvailabilityProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/** The database pool against what can use it at once, with the committed application.yaml and with overrides. */
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Database connections: the pool, the listeners and the cart reads")
class ConnectionBudgetCheckTest {

    private static final String WARNING = "Database pool too small";

    @EnableConfigurationProperties(AvailabilityProperties.class)
    static class Config {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(Config.class, ConnectionBudgetCheck.class);

    @Test
    @DisplayName("the committed settings fit: 3 x 1 + 4 + 4 + 3 = 14; 4 cart reads, 200 ms wait, socketTimeout 15 s")
    void committed(CapturedOutput output) {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            var env = context.getEnvironment();
            AvailabilityProperties availability = context.getBean(AvailabilityProperties.class);
            assertThat(availability.getPermits()).isEqualTo(4);
            assertThat(availability.getPermitWait()).isEqualTo(Duration.ofMillis(200));
            assertThat(ConnectionBudgetCheck.needed(env.getProperty("app.kafka.stock-commands.concurrency", int.class), 4))
                    .isEqualTo(14).isLessThanOrEqualTo(env.getProperty("spring.datasource.hikari.maximum-pool-size", int.class));
            assertThat(env.getProperty("spring.datasource.hikari.data-source-properties.socketTimeout")).isEqualTo("15");
        });
        assertThat(output.getAll()).doesNotContain(WARNING);
    }

    @Test
    @DisplayName("an override that no longer fits: a WARN with the numbers, and the service still starts")
    void override(CapturedOutput output) {
        runner.withPropertyValues("STOCK_COMMANDS_CONCURRENCY=2").run(context -> assertThat(context).hasNotFailed());
        assertThat(output.getAll()).contains(WARNING + ": 14 connections, but 17 may be needed");
    }

    @Test
    @DisplayName("0 or 5 permits, a negative wait or one above 1 s stops the startup")
    void limits() {
        for (String wrong : new String[]{"permits=0", "permits=5", "permit-wait=-1ms", "permit-wait=1001ms"}) {
            runner.withPropertyValues("app.availability." + wrong).run(context -> assertThat(context).as(wrong).hasFailed());
        }
        runner.withPropertyValues("app.availability.permits=1", "app.availability.permit-wait=1s")
                .run(context -> assertThat(context).hasNotFailed());
    }
}
