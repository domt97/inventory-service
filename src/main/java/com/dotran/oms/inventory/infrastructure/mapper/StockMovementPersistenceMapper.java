package com.dotran.oms.inventory.infrastructure.mapper;

import com.dotran.oms.inventory.common.mapper.InternalIdMapper;
import com.dotran.oms.inventory.domain.model.StockMovement;
import com.dotran.oms.inventory.infrastructure.persistence.entity.StockMovementEntity;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.springframework.beans.factory.annotation.Autowired;

@Mapper(
        componentModel = "spring",
        uses = InternalIdMapper.class
)
public abstract class StockMovementPersistenceMapper {

    @Autowired
    protected InternalIdMapper idMapper;

    @Mapping(target = "id", expression = "java(idMapper.toStockMovementId(entity.getId()))")
    @Mapping(target = "merchantId", expression = "java(idMapper.toMerchantId(entity.getMerchantId()))")
    @Mapping(target = "storeId", expression = "java(idMapper.toStoreId(entity.getStoreId()))")
    @Mapping(target = "inventoryId", expression = "java(idMapper.toInventoryId(entity.getInventoryId()))")
    @Mapping(target = "referenceId", expression = "java(idMapper.toReferenceId(entity.getReferenceId()))")
    @Mapping(target = "actorUserId", expression = "java(idMapper.toUserId(entity.getActorUserId()))")
    public abstract StockMovement fromEntity(StockMovementEntity entity);

    @Mapping(target = "id", source = "id.value")
    @Mapping(target = "merchantId", source = "merchantId.value")
    @Mapping(target = "storeId", source = "storeId.value")
    @Mapping(target = "inventoryId", source = "inventoryId.value")
    @Mapping(target = "referenceId", source = "referenceId.value")
    @Mapping(target = "actorUserId", source = "actorUserId.value")
    public abstract StockMovementEntity fromStockMovement(StockMovement stockMovement);
}
