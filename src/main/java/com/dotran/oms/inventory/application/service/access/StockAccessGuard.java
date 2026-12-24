package com.dotran.oms.inventory.application.service.access;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.inventory.application.metrics.StockAccessMetrics;
import com.dotran.oms.inventory.application.repository.MemberAccessRepository;
import com.dotran.oms.inventory.domain.enums.MemberRole;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Who may read and change a store's stock (ADR 0008, BR-USR-03, BR-USR-06), decided on the local copy of the memberships.
 * Every seller use case calls it <b>first</b>, inside its transaction. Not an ACTIVE member holding the store: the same
 * 404 as a missing inventory. A role that may not do it: 403.
 * <p>
 * An OWNER holds every store <b>of its merchant</b>, and the copy does not know which those are: it passes for any store
 * id, so the use case's query must filter by merchant <b>and</b> store. Reads without a row lock: a {@code FOR SHARE}
 * would make the copy's consumer wait behind sellers. Revocation is eventual (U5). The merchant's status is not checked
 * (open question Q35).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StockAccessGuard {

    private final MemberAccessRepository members;
    private final StockAccessMetrics metrics;

    /** Any member that holds the store. */
    public void requireReader(UserId actor, MerchantId merchantId, StoreId storeId) {
        role(actor, merchantId, storeId);
    }

    /** The OWNER, or a MANAGER that holds the store. */
    public void requireEditor(UserId actor, MerchantId merchantId, StoreId storeId) {
        MemberRole role = role(actor, merchantId, storeId);
        if (role != MemberRole.OWNER && role != MemberRole.MANAGER) {
            metrics.forbidden();
            throw new ForbiddenException();
        }
    }

    private MemberRole role(UserId actor, MerchantId merchantId, StoreId storeId) {
        // A missing actor is a wiring mistake (a command built without it), never an anonymous caller to let through.
        Objects.requireNonNull(actor, "actor");
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(storeId, "storeId");
        return members.activeRole(actor, merchantId, storeId).orElseThrow(() -> {
            metrics.notFound();
            log.info("Stock access refused: merchantId={} storeId={}", merchantId.getValue(), storeId.getValue());
            return new InventoryNotFoundException();
        });
    }
}
