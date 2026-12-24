package com.dotran.oms.inventory.infrastructure.config;

import com.dotran.oms.inventory.infrastructure.persistence.TransientDbFailures;

/** Why a {@code MerchantMemberChanged} record failed: the retry policy and the {@code kind} tag of its metric. */
public enum MemberFailureKind {

    /** The database cannot be reached ({@link KafkaErrorHandlingConfig#isConnectionFailure}). */
    CONNECTION,
    /** A lock timeout, deadlock, statement timeout or passed transaction deadline ({@link TransientDbFailures}). */
    TRANSIENT,
    OTHER;

    public static MemberFailureKind of(Throwable exception) {
        if (KafkaErrorHandlingConfig.isConnectionFailure(exception)) {
            return CONNECTION;
        }
        return TransientDbFailures.isTransient(exception) ? TRANSIENT : OTHER;
    }
}
