package com.dotran.oms.inventory.application.service;

import com.dotran.oms.core.util.CollectionUtils;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.mapper.InventoryMapper;
import com.dotran.oms.inventory.application.repository.InventoryRepository;
import com.dotran.oms.inventory.application.service.access.StockAccessGuard;
import com.dotran.oms.inventory.application.usecase.inventory.LoadInventoryUseCase;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.domain.model.Inventory;
import com.dotran.oms.core.annotation.UseCase;
import com.dotran.oms.core.domain.id.InventoryId;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.ProductId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.NotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@UseCase
@RequiredArgsConstructor
public class LoadInventoryService implements LoadInventoryUseCase {

    private final StockAccessGuard accessGuard;
    private final InventoryRepository repository;
    private final InventoryMapper mapper;

    @Override
    @Transactional(readOnly = true)
    public InventoryDetailDto loadInStore(UserId actor, MerchantId merchantId, StoreId storeId, InventoryId id) {
        accessGuard.requireReader(actor, merchantId, storeId);
        return repository.getByIdAndMerchantAndStore(id, merchantId, storeId)
                .map(mapper::toDetailDto)
                .orElseThrow(InventoryNotFoundException::new);
    }

    @Override
    @Transactional(readOnly = true)
    public List<InventoryDetailDto> loadProductInStore(UserId actor, MerchantId merchantId, StoreId storeId,
                                                       ProductId productId) {
        accessGuard.requireReader(actor, merchantId, storeId);
        return repository.getByMerchantStoreAndProduct(merchantId, storeId, productId).stream()
                .map(mapper::toDetailDto)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<InventoryDetailDto> loadByProductId(ProductId productId) {
        List<Inventory> inventories = repository.getByProductId(productId);

        if (CollectionUtils.isEmpty(inventories)) {
            throw new NotFoundException("No inventories found for productId: " + productId.getValue());
        }

        return inventories.stream()
                .map(mapper::toDetailDto)
                .toList();
    }
}
