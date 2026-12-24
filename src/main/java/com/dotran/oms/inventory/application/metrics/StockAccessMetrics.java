package com.dotran.oms.inventory.application.metrics;

/** Outbound port for the access guard's metrics ({@code inventory.access.denied{reason}}). Never an id or a user. */
public interface StockAccessMetrics {

    /** The caller is not an active member holding the store (answered 404). */
    void notFound();

    /** The caller holds the store, but its role may not do this (answered 403). */
    void forbidden();
}
