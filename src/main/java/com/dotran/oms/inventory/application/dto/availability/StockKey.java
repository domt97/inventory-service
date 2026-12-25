package com.dotran.oms.inventory.application.dto.availability;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.SKU;
import com.dotran.oms.core.domain.id.StoreId;

/** What names one stock row to another service. All three must match (system rule 4). */
public record StockKey(MerchantId merchantId, StoreId storeId, SKU sku) {
}
