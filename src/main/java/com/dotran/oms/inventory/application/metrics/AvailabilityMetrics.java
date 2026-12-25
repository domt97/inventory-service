package com.dotran.oms.inventory.application.metrics;

/** Outbound port for the cart read's metric ({@code inventory.availability.refused}). */
public interface AvailabilityMetrics {

    /** No permit for another cart read (answered 503). */
    void refused();
}
