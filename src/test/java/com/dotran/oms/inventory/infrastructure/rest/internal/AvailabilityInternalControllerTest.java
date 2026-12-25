package com.dotran.oms.inventory.infrastructure.rest.internal;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.inventory.application.command.GetAvailabilityCmd;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityDto;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.AvailabilityRequest;
import com.dotran.oms.inventory.infrastructure.rest.mapper.AvailabilityRestMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Hidden;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("AvailabilityInternalController")
class AvailabilityInternalControllerTest {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    @DisplayName("the request becomes the command; the answer is the contract's JSON, unknown facts as null")
    void delegatesAndMaps() throws Exception {
        UUID merchant = UUID.randomUUID();
        UUID store = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        AtomicReference<GetAvailabilityCmd> cmd = new AtomicReference<>();
        var controller = new AvailabilityInternalController(c -> {
            cmd.set(c);
            return new AvailabilityDto(List.of(new AvailabilityDto.StoreItems(merchant, store, List.of(
                    new AvailabilityDto.Item("TEA-L", true, product, true, 2), AvailabilityDto.Item.notFound("X")))));
        }, new AvailabilityRestMapper());

        var response = controller.availability(new AvailabilityRequest(List.of(
                new AvailabilityRequest.StoreItems(merchant, store, List.of("TEA-L", "X")))));

        assertThat(cmd.get()).isEqualTo(new GetAvailabilityCmd(List.of(
                new GetAvailabilityCmd.StoreItems(MerchantId.of(merchant), StoreId.of(store), List.of("TEA-L", "X")))));
        assertThat(json.readTree(json.writeValueAsString(response))).isEqualTo(json.readTree("""
                {"stores": [{"merchantId": "%s", "storeId": "%s", "skus": [
                  {"sku": "TEA-L", "found": true, "productId": "%s", "orderable": true, "available": 2},
                  {"sku": "X", "found": false, "productId": null, "orderable": null, "available": null}]}]}
                """.formatted(merchant, store, product)));
    }

    @Test
    @DisplayName("not in the public OpenAPI")
    void hidden() {
        assertThat(AvailabilityInternalController.class.isAnnotationPresent(Hidden.class)).isTrue();
    }
}
