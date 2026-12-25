package com.dotran.oms.inventory.application.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.validator.constraints.time.DurationMax;
import org.hibernate.validator.constraints.time.DurationMin;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.validation.annotation.Validated;

import java.time.Duration;

/**
 * How many cart reads one instance runs at once (ADR 0011), so that shoppers' page views never take the database connections
 * of the stock commands. The connection rule in application.yaml ({@code app.kafka.stock-commands}) counts the permits.
 * Estimates, to be measured (open question 92).
 */
@Configuration(proxyBeanMethods = false)
@ConfigurationProperties(prefix = "app.availability")
@Validated
@Getter
@Setter
public class AvailabilityProperties {

    /** Cart reads at once. */
    @Min(1)
    @Max(4)
    private int permits = 4;

    /** How long a read waits for a free permit before it is refused; the caller gives the whole call 1.5 s. */
    @NotNull
    @DurationMin
    @DurationMax(seconds = 1)
    private Duration permitWait = Duration.ofMillis(200);
}
