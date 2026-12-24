package com.dotran.oms.inventory.application.repository;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.application.command.MemberSnapshotCmd;
import com.dotran.oms.inventory.domain.enums.MemberRole;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * The local copy of stores-service's memberships ({@code merchant_member_access}, ADR 0008). Every method needs the
 * caller's transaction: the row locked by {@link #upsert} stays locked until commit, so {@link #stored} reads a row
 * nobody can change meanwhile.
 */
public interface MemberAccessRepository {

    /**
     * Inserts the member, or replaces it only when the stored version is lower and the merchant and user are the same.
     *
     * @return true when the snapshot was written
     */
    boolean upsert(MemberSnapshotCmd snapshot, Instant appliedAt);

    /** What is stored for this member, compared with the given merchant and user; empty when there is no row. */
    Optional<StoredMember> stored(UUID memberId, MerchantId merchantId, UserId userId);

    /** The role of the user's ACTIVE membership of the merchant when it covers the store; empty otherwise. No row lock. */
    Optional<MemberRole> activeRole(UserId userId, MerchantId merchantId, StoreId storeId);

    /** Only a comparison and a version leave the adapter, never the stored ids. */
    record StoredMember(boolean sameMerchantAndUser, long version) {
    }
}
