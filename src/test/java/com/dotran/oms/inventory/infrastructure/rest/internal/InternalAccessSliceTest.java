package com.dotran.oms.inventory.infrastructure.rest.internal;

import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.inventory.application.dto.availability.AvailabilityDto;
import com.dotran.oms.inventory.application.service.AvailabilityBusyException;
import com.dotran.oms.inventory.application.usecase.inventory.CreateInventoryUseCase;
import com.dotran.oms.inventory.application.usecase.inventory.GetAvailabilityUseCase;
import com.dotran.oms.inventory.infrastructure.rest.exception.InventoryExceptionHandler;
import com.dotran.oms.inventory.infrastructure.rest.mapper.AvailabilityRestMapper;
import com.dotran.oms.inventory.infrastructure.rest.mapper.InventoryRestMapper;
import com.dotran.oms.inventory.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.TransactionTimedOutException;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Who may call which {@code /internal} path, with the committed settings, and the limits of {@code availability}. An empty
 * body to the create is a 400 from its controller: the request got through the chain. {@code jwt()} bypasses the decoder:
 * that a token with another audience is a 401 is oms-core's test.
 */
@WebMvcTest(controllers = {InventoryInternalController.class, AvailabilityInternalController.class}, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, InventoryExceptionHandler.class, AvailabilityRestMapper.class, MdcProperties.class, RequestLoggingProperties.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("/internal: security slice")
class InternalAccessSliceTest {

    @Autowired private MockMvc mvc;
    @MockBean private GetAvailabilityUseCase availability;
    @MockBean private CreateInventoryUseCase create;
    @MockBean private InventoryRestMapper inventoryRestMapper;

    @BeforeEach
    void answers() {
        when(availability.get(any())).thenReturn(new AvailabilityDto(List.of()));
    }

    private static MockHttpServletRequestBuilder availability(String body) {
        return post("/internal/v1/inventory/availability").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder availability() {
        return availability(stores(1, 1));
    }

    private static MockHttpServletRequestBuilder create() {
        return post("/internal/v1/inventory/inventories").contentType(MediaType.APPLICATION_JSON).content("");
    }

    private static String store(String storeId, int codes) {
        return "{\"merchantId\": \"" + UUID.randomUUID() + "\", \"storeId\": \"" + storeId + "\", \"skus\": ["
                + IntStream.range(0, codes).mapToObj(i -> "\"S" + i + "\"").collect(Collectors.joining(",")) + "]}";
    }

    private static String stores(int count, int codesEach) {
        return "{\"stores\": [" + IntStream.range(0, count).mapToObj(i -> store(UUID.randomUUID().toString(), codesEach))
                .collect(Collectors.joining(",")) + "]}";
    }

    private static RequestPostProcessor token(String client) {
        return jwt().jwt(j -> {
            j.subject("service-account").audience(List.of("oms-internal"));
            if (client != null) {
                j.claim("azp", client);
            }
        });
    }

    @Test
    @DisplayName("each path only for its own client: the create for ops, availability for cart-service; others 403, nothing read")
    void namedClients() throws Exception {
        mvc.perform(create().with(token("ops"))).andExpect(status().isBadRequest());
        for (String client : new String[]{"cart-service", "order-service", "oms-gateway", "OPS", "", null}) {
            mvc.perform(create().with(token(client))).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        for (String client : new String[]{"ops", "order-service", "oms-gateway", "Cart-Service", "", null}) {
            mvc.perform(availability().with(token(client))).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        verifyNoInteractions(create, availability);
        mvc.perform(availability().with(token("cart-service"))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("no token or a malformed one 401, nothing read")
    void withoutToken() throws Exception {
        mvc.perform(availability()).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(availability().header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
        verifyNoInteractions(availability);
    }

    @Test
    @DisplayName("a path or method without an entry: 403 for every client, 401 without a token")
    void unnamedPath() throws Exception {
        for (String client : List.of("ops", "cart-service")) {
            for (MockHttpServletRequestBuilder unnamed : List.of(get("/internal/v1/inventory/availability"),
                    post("/internal/v1/inventory/availability/x"), post("/internal/v1/inventory/other"), post("/internal/x"))) {
                mvc.perform(unnamed.with(token(client))).andExpect(status().isForbidden());
            }
        }
        mvc.perform(post("/internal/v1/inventory/other")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("10 stores and 100 codes pass, null and blank codes too")
    void limits() throws Exception {
        for (String body : List.of(stores(10, 10), stores(1, 100), "{\"stores\": [{\"merchantId\": \"" + UUID.randomUUID()
                + "\", \"storeId\": \"" + UUID.randomUUID() + "\", \"skus\": [null, \"\"]}]}")) {
            mvc.perform(availability(body).with(token("cart-service"))).andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("anything outside the limits is a 400, nothing read, and no code in the log")
    void refused(CapturedOutput output) throws Exception {
        String id = UUID.randomUUID().toString();
        for (String body : List.of("{}", "{\"stores\": null}", "{\"stores\": []}", "{\"stores\": [null]}", stores(11, 1),
                stores(1, 0), "{\"stores\": [{\"storeId\": \"" + id + "\", \"skus\": [\"SECRET-SKU\"]}]}",
                "{\"stores\": [{\"merchantId\": \"" + id + "\", \"skus\": [\"A\"]}]}",
                "{\"stores\": [{\"merchantId\": \"" + id + "\", \"storeId\": \"" + id + "\"}]}",
                "{\"stores\": [{\"merchantId\": \"" + id + "\", \"storeId\": \"x\", \"skus\": [\"A\"]}]}", "not json")) {
            mvc.perform(availability(body).with(token("cart-service"))).andExpect(status().isBadRequest());
        }
        for (String body : List.of(stores(1, 101), stores(2, 51), "{\"stores\": [" + store(id, 1) + "," + store(id, 1) + "]}")) {
            mvc.perform(availability(body).with(token("cart-service"))).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0]").value("stores: each store once, at most 100 SKU codes in all"));
        }
        verifyNoInteractions(availability);
        assertThat(output.getAll()).doesNotContain("SECRET-SKU");
    }

    @Test
    @DisplayName("no free permit: 503 AVAILABILITY_BUSY; a query that was cut off: 503 STOCK_BUSY; both with Retry-After, no stack trace")
    void busy(CapturedOutput output) throws Exception {
        when(availability.get(any())).thenThrow(new AvailabilityBusyException());
        mvc.perform(availability().with(token("cart-service"))).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("AVAILABILITY_BUSY"));
        doThrow(new TransactionTimedOutException("deadline")).when(availability).get(any());
        mvc.perform(availability().with(token("cart-service"))).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("STOCK_BUSY"));
        assertThat(output.getAll()).contains("Availability read refused: no permit").doesNotContain("\tat com.dotran");
    }

    @Nested
    // every mistake ENFORCE refuses to start with: the former setting, a wrong path, a blank client
    @TestPropertySource(properties = {"oms.security.internal-mode=OPEN", "app.security.internal-clients=ops",
            "app.security.internal-access[0].path=nonsense", "app.security.internal-access[0].clients="})
    @DisplayName("the emergency switch, internal-mode OPEN, with broken lists")
    class Open {

        /** This class's own context: the outer fields belong to the one with the committed settings. */
        @Autowired private MockMvc openMvc;
        @Autowired private GetAvailabilityUseCase openAvailability;

        @Test
        @DisplayName("no token and any client pass, whatever the list says; a malformed token is still 401")
        void open() throws Exception {
            when(openAvailability.get(any())).thenReturn(new AvailabilityDto(List.of()));
            openMvc.perform(availability()).andExpect(status().isOk());
            openMvc.perform(availability().with(token("order-service"))).andExpect(status().isOk());
            openMvc.perform(availability().header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
        }
    }
}
