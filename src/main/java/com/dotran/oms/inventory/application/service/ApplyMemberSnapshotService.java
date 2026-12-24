package com.dotran.oms.inventory.application.service;

import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.inventory.application.command.MemberSnapshotCmd;
import com.dotran.oms.inventory.application.repository.MemberAccessRepository;
import com.dotran.oms.inventory.application.repository.MemberAccessRepository.StoredMember;
import com.dotran.oms.inventory.application.repository.TransactionTimeoutRepository;
import com.dotran.oms.inventory.application.usecase.access.ApplyMemberSnapshotUseCase;
import com.dotran.oms.inventory.domain.exception.MemberSnapshotMismatchException;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

/**
 * Applies a membership snapshot to {@code merchant_member_access} in one bounded transaction (one row, no remote call). The
 * version guard is in the upsert; when it writes nothing, the row (locked by the upsert until commit) is compared:
 * another merchant or user first (poison), then the version (SKIPPED). Idempotency key: (member, version).
 */
@UseCase
@RequiredArgsConstructor
public class ApplyMemberSnapshotService implements ApplyMemberSnapshotUseCase {

    static final int TIMEOUT_SECONDS = 5;
    static final Duration LOCK_TIMEOUT = Duration.ofSeconds(2);
    static final Duration STATEMENT_TIMEOUT = Duration.ofSeconds(3);

    private final MemberAccessRepository repository;
    private final TransactionTimeoutRepository timeouts;
    private final Clock clock;

    @Override
    @Transactional(timeout = TIMEOUT_SECONDS)
    public Outcome apply(MemberSnapshotCmd cmd) {
        timeouts.applyLocal(LOCK_TIMEOUT, STATEMENT_TIMEOUT);
        if (repository.upsert(cmd, clock.instant().truncatedTo(ChronoUnit.MICROS))) {
            return Outcome.APPLIED;
        }
        Optional<StoredMember> stored = repository.stored(cmd.memberId(), cmd.merchantId(), cmd.userId());
        if (stored.isEmpty()) {
            // The conflicting row existed for the upsert and no code deletes rows: retry.
            throw new IllegalStateException("merchant_member_access row vanished after a conflict");
        }
        if (!stored.get().sameMerchantAndUser()) {
            throw new MemberSnapshotMismatchException();
        }
        if (stored.get().version() >= cmd.version()) {
            return Outcome.SKIPPED;
        }
        // Lower stored version with the same merchant and user: the guard should have written. Impossible while the
        // upsert holds the row lock; retry rather than guess.
        throw new IllegalStateException("merchant_member_access guard wrote nothing for a newer version");
    }
}
