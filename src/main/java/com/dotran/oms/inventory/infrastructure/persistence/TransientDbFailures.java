package com.dotran.oms.inventory.infrastructure.persistence;

import org.springframework.transaction.TransactionTimedOutException;

import java.sql.SQLException;
import java.util.Set;

/** Database failures that may pass on the next try: a lock timeout, deadlock, cancelled statement or passed deadline. */
public final class TransientDbFailures {

    /** lock_timeout, deadlock, cancelled statement. */
    private static final Set<String> STATES = Set.of("55P03", "40P01", "57014");

    private TransientDbFailures() {
    }

    /**
     * By SQL state, never by Spring's exception class: a 55P03 on plain JDBC is an {@code UncategorizedSQLException}.
     * A passed deadline is a {@link TransactionTimedOutException} on plain JDBC and Hibernate's own
     * {@code TransactionException} on the first statement of the transaction, which runs on Hibernate. The same Hibernate
     * exception is what remains of a connection that died under a transaction (its rollback fails too): transient as well.
     */
    public static boolean isTransient(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransactionTimedOutException
                    || cause instanceof org.hibernate.TransactionException
                    || cause instanceof SQLException sql && sql.getSQLState() != null
                            && STATES.contains(sql.getSQLState())) {
                return true;
            }
        }
        return false;
    }
}
