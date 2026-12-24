package com.dotran.oms.inventory.domain.exception;

import com.dotran.oms.core.exception.NotFoundException;

/**
 * The one 404 of the seller endpoints: no such inventory for this merchant and store, or the caller may not act for the
 * store. The same answer for both, so it never says whether the inventory exists.
 */
public class InventoryNotFoundException extends NotFoundException {

    public InventoryNotFoundException() {
        super("Inventory not found");
    }
}
