package com.dotran.oms.inventory.infrastructure.config;

import org.springframework.transaction.TransactionTimedOutException;

import java.sql.SQLException;
import java.util.Set;

/** Why a {@code MerchantMemberChanged} record failed: the retry policy and the {@code kind} tag of its metric. */
public enum MemberFailureKind {

    /** The database cannot be reached ({@link KafkaErrorHandlingConfig#isConnectionFailure}). */
    CONNECTION,
    /** A lock timeout, deadlock, statement timeout or passed transaction deadline: may pass on the next try. */
    TRANSIENT,
    OTHER;

    /** lock_timeout, deadlock, cancelled statement. */
    private static final Set<String> TRANSIENT_STATES = Set.of("55P03", "40P01", "57014");

    /**
     * By SQL state, never by Spring's exception class: a 55P03 on plain JDBC is an {@code UncategorizedSQLException}.
     * A passed deadline is a {@link TransactionTimedOutException} on plain JDBC and Hibernate's own
     * {@code TransactionException} on the first statement of the transaction, which runs on Hibernate.
     */
    public static MemberFailureKind of(Throwable exception) {
        if (KafkaErrorHandlingConfig.isConnectionFailure(exception)) {
            return CONNECTION;
        }
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransactionTimedOutException
                    || cause instanceof org.hibernate.TransactionException
                    || cause instanceof SQLException sql && sql.getSQLState() != null
                            && TRANSIENT_STATES.contains(sql.getSQLState())) {
                return TRANSIENT;
            }
        }
        return OTHER;
    }
}
