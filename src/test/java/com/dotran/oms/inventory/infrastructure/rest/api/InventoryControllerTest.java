package com.dotran.oms.inventory.infrastructure.rest.api;

import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.usecase.inventory.LoadInventoryUseCase;
import com.dotran.oms.inventory.infrastructure.rest.dto.response.InventoryDetailResponse;
import com.dotran.oms.inventory.infrastructure.rest.mapper.InventoryRestMapper;
import com.dotran.oms.core.domain.id.ProductId;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("InventoryController")
class InventoryControllerTest {

    @Mock
    private LoadInventoryUseCase loadInventoryUseCase;

    @Mock
    private InventoryRestMapper restMapper;

    @InjectMocks
    private InventoryController controller;

    @Test
    @DisplayName("getAllProductInventory — calls loadByProductId with wrapped ProductId, maps result list")
    void shouldGetAllProductInventory() {
        UUID productUUID = UUID.randomUUID();
        InventoryDetailDto dto = mock(InventoryDetailDto.class);
        InventoryDetailResponse response = mock(InventoryDetailResponse.class);

        when(loadInventoryUseCase.loadByProductId(ProductId.of(productUUID))).thenReturn(List.of(dto));
        when(restMapper.toInventoryDetailResponseList(List.of(dto))).thenReturn(List.of(response));

        List<InventoryDetailResponse> result = controller.getAllProductInventory(productUUID);

        assertEquals(1, result.size());
        assertSame(response, result.get(0));
        verify(loadInventoryUseCase).loadByProductId(ProductId.of(productUUID));
    }
}
