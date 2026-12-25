package com.dotran.oms.inventory.infrastructure.rest.mapper;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.inventory.application.command.GetAvailabilityCmd;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityDto;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.AvailabilityRequest;
import com.dotran.oms.inventory.infrastructure.rest.dto.response.AvailabilityResponse;
import org.springframework.stereotype.Component;

@Component
public class AvailabilityRestMapper {

    public GetAvailabilityCmd toCmd(AvailabilityRequest request) {
        return new GetAvailabilityCmd(request.getStores().stream()
                .map(s -> new GetAvailabilityCmd.StoreItems(MerchantId.of(s.getMerchantId()), StoreId.of(s.getStoreId()),
                        s.getSkus()))
                .toList());
    }

    public AvailabilityResponse toResponse(AvailabilityDto dto) {
        return new AvailabilityResponse(dto.stores().stream()
                .map(s -> new AvailabilityResponse.StoreItems(s.merchantId(), s.storeId(), s.skus().stream()
                        .map(i -> new AvailabilityResponse.Item(i.sku(), i.found(), i.productId(), i.orderable(), i.available()))
                        .toList()))
                .toList());
    }
}
