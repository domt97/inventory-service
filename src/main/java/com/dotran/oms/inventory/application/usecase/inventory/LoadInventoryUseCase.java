package com.dotran.oms.inventory.application.usecase.inventory;

import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;

import java.util.List;

public interface LoadInventoryUseCase {

    /** One inventory of the store, for a member that holds it. */
    InventoryDetailDto loadInStore(UserId actor, MerchantId merchantId, StoreId storeId, InventoryId id);

    /** The product's inventories in the store, for a member that holds it; empty when there is none. */
    List<InventoryDetailDto> loadProductInStore(UserId actor, MerchantId merchantId, StoreId storeId, ProductId productId);

    /** The storefront's anonymous availability read (BR-USR-05): any store's product, no access check. */
    List<InventoryDetailDto> loadByProductId(ProductId productId);
}
