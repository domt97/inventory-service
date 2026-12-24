package com.dotran.oms.inventory.domain.exception;

import com.dotran.oms.core.exception.BusinessException;

/** The key already made another adjustment of this inventory (BR-INV-12): that one was applied, this one was not (409). */
public class IdempotencyKeyReusedException extends BusinessException {

    public static final String CODE = "IDEMPOTENCY_KEY_REUSED";

    public IdempotencyKeyReusedException() {
        super("This key was already used for another adjustment, which was applied", CODE);
    }
}
