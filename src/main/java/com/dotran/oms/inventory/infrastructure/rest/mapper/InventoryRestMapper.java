package com.dotran.oms.inventory.infrastructure.rest.mapper;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.mapper.IdMapper;
import com.dotran.oms.inventory.application.command.AdjustStockCmd;
import com.dotran.oms.inventory.application.command.CreateInventoryCmd;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.AdjustStockRequest;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.CreateInventoryRequest;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.StockAdjustmentRequest;
import com.dotran.oms.inventory.infrastructure.rest.dto.response.InventoryDetailResponse;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.UUID;

@Mapper(componentModel = "spring", uses = {
        IdMapper.class
})
public abstract class InventoryRestMapper {

    @Autowired
    protected IdMapper idMapper;

    @Mapping(target = "merchantId", expression = "java(idMapper.toMerchantId(request.getMerchantId()))")
    @Mapping(target = "storeId", expression = "java(idMapper.toStoreId(request.getStoreId()))")
    @Mapping(target = "productId", expression = "java(idMapper.toProductId(request.getProductId()))")
    @Mapping(target = "skus", expression = "java(idMapper.toSKUList(request.getSkus()))")
    public abstract CreateInventoryCmd toCreateInventoryCmd(CreateInventoryRequest request);

    @Mapping(target = "merchantId", expression = "java(idMapper.toMerchantId(request.getMerchantId()))")
    @Mapping(target = "storeId", expression = "java(idMapper.toStoreId(request.getStoreId()))")
    @Mapping(target = "inventoryId", expression = "java(idMapper.toInventoryId(inventoryId))")
    @Mapping(target = "actor", source = "actor")
    @Mapping(target = "quantity", expression = "java(request.getQuantity().longValueExact())")
    @Mapping(target = "movementType", source = "request.movementType")
    @Mapping(target = "referenceType", source = "request.referenceType")
    @Mapping(target = "referenceId", expression = "java(idMapper.toReferenceId(request.getReferenceId()))")
    @Mapping(target = "reason", source = "request.reason")
    @Mapping(target = "idempotencyKey", ignore = true)
    public abstract AdjustStockCmd toAdjustStockCmd(UserId actor, UUID inventoryId, AdjustStockRequest request);

    @Mapping(target = "actor", source = "actor")
    @Mapping(target = "merchantId", expression = "java(idMapper.toMerchantId(merchantId))")
    @Mapping(target = "storeId", expression = "java(idMapper.toStoreId(storeId))")
    @Mapping(target = "inventoryId", expression = "java(idMapper.toInventoryId(inventoryId))")
    @Mapping(target = "quantity", expression = "java(request.getQuantity().longValueExact())")
    @Mapping(target = "movementType", source = "request.movementType")
    @Mapping(target = "referenceType", source = "request.referenceType")
    @Mapping(target = "referenceId", expression = "java(idMapper.toReferenceId(request.getReferenceId()))")
    @Mapping(target = "reason", source = "request.reason")
    @Mapping(target = "idempotencyKey", source = "idempotencyKey")
    public abstract AdjustStockCmd toAdjustStockCmd(UserId actor, UUID merchantId, UUID storeId, UUID inventoryId,
                                                    UUID idempotencyKey, StockAdjustmentRequest request);

    public abstract InventoryDetailResponse toInventoryDetailResponse(InventoryDetailDto inventoryDetailDto);

    public abstract List<InventoryDetailResponse> toInventoryDetailResponseList(List<InventoryDetailDto> inventoryDetailDtoList);
}
