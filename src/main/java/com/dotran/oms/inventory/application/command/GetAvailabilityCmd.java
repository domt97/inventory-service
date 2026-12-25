package com.dotran.oms.inventory.application.command;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;

import java.util.List;

/** The codes of a cart, per store (ADR 0011). The codes are as sent: null, blank and repeated ones are possible. */
public record GetAvailabilityCmd(List<StoreItems> stores) {

    public record StoreItems(MerchantId merchantId, StoreId storeId, List<String> skus) {
    }
}
