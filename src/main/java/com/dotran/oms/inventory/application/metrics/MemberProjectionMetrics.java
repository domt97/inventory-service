package com.dotran.oms.inventory.application.metrics;

/**
 * Outbound port for the metrics of the membership projection (prefix {@code inventory.access.projection.}). Tags never
 * carry an id.
 */
public interface MemberProjectionMetrics {

    /** A snapshot was stored (counted after commit). */
    void applied();

    /** A snapshot was already stored or older (counted after commit). */
    void skipped();

    /**
     * One failed attempt of a {@code MerchantMemberChanged} record, whatever happens next (another try or the
     * dead-letter topic); kind CONNECTION, TRANSIENT or OTHER.
     */
    void failed(String kind);

    /** A {@code MerchantMemberChanged} record was sent to its dead-letter topic: that member's access is now stale. */
    void deadLettered();
}
