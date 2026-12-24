package com.dotran.oms.inventory.application.usecase.access;

import com.dotran.oms.inventory.application.command.MemberSnapshotCmd;

public interface ApplyMemberSnapshotUseCase {

    /**
     * Stores the snapshot in the local access projection when its version is higher than the stored one. Idempotent: a
     * redelivered, replayed or older snapshot changes nothing (SKIPPED).
     *
     * @throws com.dotran.oms.inventory.domain.exception.MemberSnapshotMismatchException when the member is
     *         already stored for another merchant or user (poison)
     */
    Outcome apply(MemberSnapshotCmd cmd);

    enum Outcome {
        /** The snapshot is now the stored one. */
        APPLIED,
        /** The stored snapshot has the same or a higher version: nothing written. */
        SKIPPED
    }
}
