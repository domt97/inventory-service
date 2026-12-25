package com.dotran.oms.inventory.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.GlobalExceptionHandler;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.inventory.application.command.AdjustStockCmd;
import com.dotran.oms.inventory.application.command.ListStockMovementsCmd;
import com.dotran.oms.inventory.application.dto.InventoryDetailDto;
import com.dotran.oms.inventory.application.dto.StockMovementCursor;
import com.dotran.oms.inventory.application.dto.StockMovementDto;
import com.dotran.oms.inventory.application.dto.StockMovementPage;
import com.dotran.oms.inventory.application.usecase.inventory.AdjustStockUseCase;
import com.dotran.oms.inventory.application.usecase.inventory.CreateInventoryUseCase;
import com.dotran.oms.inventory.application.usecase.inventory.GetAvailabilityUseCase;
import com.dotran.oms.inventory.application.usecase.inventory.LoadInventoryUseCase;
import com.dotran.oms.inventory.application.usecase.movement.GetStockMovementsUseCase;
import com.dotran.oms.inventory.common.mapper.InternalIdMapperImpl;
import com.dotran.oms.inventory.domain.exception.IdempotencyKeyReusedException;
import com.dotran.oms.inventory.domain.exception.InsufficientStockException;
import com.dotran.oms.inventory.domain.exception.InventoryNotFoundException;
import com.dotran.oms.inventory.infrastructure.rest.exception.InventoryExceptionHandler;
import com.dotran.oms.inventory.infrastructure.rest.mapper.AvailabilityRestMapper;
import com.dotran.oms.inventory.infrastructure.rest.mapper.InventoryRestMapperImpl;
import com.dotran.oms.inventory.infrastructure.rest.mapper.StockMovementRestMapperImpl;
import com.dotran.oms.inventory.infrastructure.security.InternalAccess;
import com.dotran.oms.inventory.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every handler of the service has a decided access (a new one fails here until it is decided), and what a caller gets:
 * 401, 403, 404 and 400 bodies. The use cases are mocked: that each of them checks the store is proven by their own tests
 * and StockAccessIT. Never the whole application: its Kafka and SQS listeners would take the local stack's messages.
 * {@code jwt()} bypasses the decoder, so issuer, audience and expiry are oms-core's tests.
 */
@WebMvcTest(properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
}, includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.dotran\\.oms\\.inventory\\.infrastructure\\.rest\\..*Controller"))
@Import({SecurityConfig.class, InventoryExceptionHandler.class, GlobalExceptionHandler.class, InventoryRestMapperImpl.class, AvailabilityRestMapper.class,
        StockMovementRestMapperImpl.class, InternalIdMapperImpl.class, MdcProperties.class, RequestLoggingProperties.class})
@ExtendWith(OutputCaptureExtension.class)
@DisplayName("Endpoint access matrix")
class EndpointAccessMatrixTest {

    enum Access {
        /** A user token, then StockAccessGuard. */
        MEMBER,
        /** The storefront's read, no token (BR-USR-05). */
        ANONYMOUS,
        /** The services in app.security.internal-access, per path (InternalAccessSliceTest). */
        INTERNAL
    }

    private static final String STORE = "/v1/inventory/merchants/{merchantId}/stores/{storeId}";
    private static final Map<String, Access> EXPECTED = new TreeMap<>(Map.of(
            "GET " + STORE + "/inventories/{inventoryId}", Access.MEMBER,
            "GET " + STORE + "/products/{productId}/inventories", Access.MEMBER,
            "GET " + STORE + "/inventories/{inventoryId}/stock-movements", Access.MEMBER,
            "POST " + STORE + "/inventories/{inventoryId}/stock-adjustments", Access.MEMBER,
            "GET /v1/inventory/inventories/products/{productId}", Access.ANONYMOUS,
            "POST /internal/v1/inventory/inventories", Access.INTERNAL,
            "POST /internal/v1/inventory/availability", Access.INTERNAL));

    private static final UserId ACTOR = UserId.of("kc-lan");

    private final UUID merchant = UUID.randomUUID();
    private final UUID store = UUID.randomUUID();
    private final UUID inventory = UUID.randomUUID();
    private final String storePath = "/v1/inventory/merchants/" + merchant + "/stores/" + store;
    private final String adjustPath = storePath + "/inventories/" + inventory + "/stock-adjustments";
    private final String movementsPath = storePath + "/inventories/" + inventory + "/stock-movements";
    /** Removed (rollout step 13): the adjust without a key and the read by id alone, and the unpaged history. */
    private final String removedPath = "/v1/inventory/inventories/" + inventory;
    private final String removedMovementsPath = "/v1/inventory/inventories/stock-movements/" + inventory;

    @Autowired private MockMvc mvc;
    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping mappings;
    @MockBean private AdjustStockUseCase adjust;
    @MockBean private LoadInventoryUseCase load;
    @MockBean private GetStockMovementsUseCase movements;
    @MockBean private CreateInventoryUseCase create;
    @MockBean private GetAvailabilityUseCase availability;

    private static RequestPostProcessor lan() {
        return jwt().jwt(token -> token.subject(ACTOR.getValue()).audience(List.of("oms-api")));
    }

    private static final String KEY = "Idempotency-Key";
    private static final UUID SOME_KEY = UUID.randomUUID();

    private static MockHttpServletRequestBuilder jsonWithoutKey(String path, String body) {
        return post(path).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    /** With a valid key, so that a 400 is about the body. */
    private static MockHttpServletRequestBuilder json(String path, String body) {
        return jsonWithoutKey(path, body).header(KEY, SOME_KEY.toString().toUpperCase());
    }

    private String body(String quantity, String extra) {
        return "{\"movementType\":\"RECEIVE\",\"quantity\":" + quantity + extra + "}";
    }

    @BeforeEach
    void answers() {
        when(adjust.adjust(any())).thenReturn(InventoryDetailDto.builder().id(inventory).quantity(15L).reservedQuantity(0L)
                .availableQuantity(15L).build());
    }

    @Test
    @DisplayName("every handler of the application's controllers has exactly one decided access")
    void everyHandlerHasAnAccess() {
        TreeSet<String> actual = new TreeSet<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
            if (!e.getValue().getBeanType().getPackageName().startsWith("com.dotran.oms.inventory")) {
                continue;
            }
            for (var method : e.getKey().getMethodsCondition().getMethods()) {
                for (String pattern : e.getKey().getPatternValues()) {
                    actual.add(method + " " + pattern);
                }
            }
        }
        assertThat(actual).containsExactlyInAnyOrderElementsOf(EXPECTED.keySet());
    }

    @Test
    @DisplayName("every /internal handler has a client list, and every list a handler")
    void internalHandlersHaveClients(@Autowired InternalAccess access) {
        assertThat(access.getInternalAccess()).extracting(InternalAccess.Entry::getPath).containsExactlyInAnyOrderElementsOf(
                EXPECTED.entrySet().stream().filter(e -> e.getValue() == Access.INTERNAL).map(Map.Entry::getKey).toList());
    }

    @Test
    @DisplayName("without a token: MEMBER and INTERNAL 401 and no use case called; ANONYMOUS passes the chain")
    void withoutToken() throws Exception {
        for (Map.Entry<String, Access> e : EXPECTED.entrySet()) {
            String[] parts = e.getKey().split(" ", 2);
            String path = parts[1].replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
            int status = mvc.perform(request(HttpMethod.valueOf(parts[0]), path)).andReturn().getResponse().getStatus();
            if (e.getValue() != Access.ANONYMOUS) {
                assertThat(status).as(e.getKey()).isEqualTo(401);
            } else {
                assertThat(status).as(e.getKey()).isNotIn(401, 403);
            }
        }
        verifyNoInteractions(adjust, movements, create, availability);
        verify(load).loadByProductId(any()); // the anonymous read, and nothing else
        org.mockito.Mockito.verifyNoMoreInteractions(load);
    }

    @Test
    @DisplayName("/internal: ops passes the chain; another service, a staff client or no azp 403; a malformed token 401")
    void internalClients() throws Exception {
        // An empty body is a 400 from the controller, so the request got through the chain.
        mvc.perform(internalCreate().with(serviceToken("ops"))).andExpect(status().isBadRequest());
        for (String client : new String[]{"order-service", "oms-gateway", "OPS", "", null}) {
            mvc.perform(internalCreate().with(serviceToken(client))).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        mvc.perform(internalCreate().header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
        verifyNoInteractions(create);
    }

    private static MockHttpServletRequestBuilder internalCreate() {
        return post("/internal/v1/inventory/inventories").contentType(MediaType.APPLICATION_JSON).content("");
    }

    private static RequestPostProcessor serviceToken(String client) {
        return jwt().jwt(token -> {
            token.subject("service-account").audience(List.of("oms-internal"));
            if (client != null) {
                token.claim("azp", client);
            }
        });
    }

    @Test
    @DisplayName("the removed paths are 401 without a token and 404 with one, no use case called; actuator is closed on this port")
    void removedAndActuator(CapturedOutput output) throws Exception {
        for (Supplier<MockHttpServletRequestBuilder> removed : List.<Supplier<MockHttpServletRequestBuilder>>of(
                () -> get(removedPath), () -> json(removedPath, body("1", "")), () -> get(removedMovementsPath))) {
            mvc.perform(removed.get()).andExpect(status().isUnauthorized());
            mvc.perform(removed.get().with(lan())).andExpect(status().isNotFound());
        }
        mvc.perform(get("/actuator/health")).andExpect(status().isUnauthorized());
        verifyNoInteractions(load, adjust, movements);
        assertThat(output.getAll()).doesNotContain("ERROR");
    }

    @Test
    @DisplayName("the adjust passes the token's user, the merchant, the store and whole units to the use case")
    void adjustPassesTheActor() throws Exception {
        mvc.perform(json(adjustPath, body("15", "")).with(lan())).andExpect(status().isOk())
                .andExpect(jsonPath("$.quantity").value(15));

        ArgumentCaptor<AdjustStockCmd> cmd = ArgumentCaptor.forClass(AdjustStockCmd.class);
        verify(adjust).adjust(cmd.capture());
        assertThat(cmd.getValue().getActor()).isEqualTo(ACTOR);
        assertThat(cmd.getValue().getMerchantId()).isEqualTo(MerchantId.of(merchant));
        assertThat(cmd.getValue().getStoreId()).isEqualTo(StoreId.of(store));
        assertThat(cmd.getValue().getQuantity()).isEqualTo(15L);
        // Upper case is the same key.
        assertThat(cmd.getValue().getIdempotencyKey()).isEqualTo(SOME_KEY);
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "0", "-1", "2.7", "18446744073709551621", "1e400", "1e2147483647"})
    @DisplayName("a quantity that is not a positive whole number in range is 400, and nothing is adjusted")
    void badQuantities(String quantity) throws Exception {
        mvc.perform(json(adjustPath, body(quantity, "")).with(lan())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0]").value(org.hamcrest.Matchers.startsWith("quantity: ")));
        verifyNoInteractions(adjust);
    }

    @Test
    @DisplayName("a text longer than its column or with a NUL character is 400 and never logged; the column's width passes")
    void badTexts(CapturedOutput output) throws Exception {
        for (String extra : new String[]{",\"reason\":\"PRIVATE-NOTE" + "x".repeat(256) + "\"", ",\"reason\":\"PRIVATE-NOTE\\u0000b\"",
                ",\"referenceType\":\"PRIVATE-NOTE" + "x".repeat(51) + "\"", ",\"referenceType\":\"\\u0000\"", ",\"reason\":\"PRIVATE-NOTE\\ud83d\""}) {
            mvc.perform(json(adjustPath, body("1", extra)).with(lan())).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.error").value("Validation failed")).andExpect(jsonPath("$.errors.length()").value(1))
                    .andExpect(content().string(not(containsString("PRIVATE-NOTE"))));
        }
        verifyNoInteractions(adjust);
        assertThat(output.getAll()).contains("Validation failed: 1 field error(s)").doesNotContain("PRIVATE-NOTE");
        mvc.perform(json(adjustPath, body("1", ",\"reason\":\"" + "x".repeat(252) + "\\n\\ud83d\\ude00\"")).with(lan())).andExpect(status().isOk());
    }

    @Test
    @DisplayName("refused: 404 with one message and one INFO line, no stack trace; wrong role 403 FORBIDDEN")
    void refusals(CapturedOutput output) throws Exception {
        when(load.loadInStore(any(), any(), any(), any())).thenThrow(new InventoryNotFoundException());
        when(movements.page(any())).thenThrow(new InventoryNotFoundException());
        for (String path : new String[]{storePath + "/inventories/" + inventory, movementsPath}) {
            mvc.perform(get(path).with(lan())).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("Inventory not found")).andExpect(jsonPath("$.status").value(404));
        }
        when(adjust.adjust(any())).thenThrow(new ForbiddenException());
        mvc.perform(json(adjustPath, body("1", "")).with(lan())).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        assertThat(output.getAll()).contains("Not found: Inventory not found").doesNotContain("\tat com.dotran.oms.inventory")
                .doesNotContain("ERROR");
    }

    @Test
    @DisplayName("the movements page: defaults, cursor round trip, {items, nextCursor}")
    void movementPages() throws Exception {
        StockMovementCursor cursor = new StockMovementCursor(Instant.parse("2026-12-24T08:00:00.123456Z"), 240);
        when(movements.page(any())).thenReturn(new StockMovementPage(
                List.of(StockMovementDto.builder().id(240L).quantity(5L).build()), cursor));
        String response = mvc.perform(get(movementsPath).with(lan())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(240)).andReturn().getResponse().getContentAsString();
        String next = com.jayway.jsonpath.JsonPath.read(response, "$.nextCursor");
        mvc.perform(get(movementsPath).queryParam("pageSize", "50").queryParam("after", next).with(lan())).andExpect(status().isOk());

        ArgumentCaptor<ListStockMovementsCmd> cmd = ArgumentCaptor.forClass(ListStockMovementsCmd.class);
        verify(movements, org.mockito.Mockito.times(2)).page(cmd.capture());
        assertThat(cmd.getAllValues().get(0).pageSize()).isEqualTo(20);
        assertThat(cmd.getAllValues().get(0).after()).isNull();
        assertThat(cmd.getAllValues().get(0).actor()).isEqualTo(ACTOR);
        assertThat(cmd.getAllValues().get(1).pageSize()).isEqualTo(50);
        assertThat(cmd.getAllValues().get(1).after()).isEqualTo(cursor);
    }

    @ParameterizedTest
    @ValueSource(strings = {"pageSize=0", "pageSize=51", "pageSize=abc-secret", "pageSize=", "after=abc-secret", "after="})
    @DisplayName("a bad page size or cursor is 400 and the value is not repeated")
    void badPaging(String query) throws Exception {
        String[] parts = query.split("=", 2);
        mvc.perform(get(movementsPath).queryParam(parts[0], parts[1]).with(lan())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400)).andExpect(content().string(not(containsString("abc-secret"))));
        verifyNoInteractions(movements);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "abc-secret", "1-1-1-1-1", "null"})
    @DisplayName("a key that is not a UUID is 400, not repeated in the answer, nothing adjusted")
    void badKeys(String key) throws Exception {
        mvc.perform(jsonWithoutKey(adjustPath, body("1", "")).header(KEY, key).with(lan())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Idempotency-Key must be one UUID"));
        verifyNoInteractions(adjust);
    }

    @Test
    @DisplayName("the key is required: none or two are 400")
    void keyRequired() throws Exception {
        mvc.perform(jsonWithoutKey(adjustPath, body("1", "")).with(lan())).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Idempotency-Key must be one UUID"));
        mvc.perform(jsonWithoutKey(adjustPath, body("1", "")).header(KEY, SOME_KEY, UUID.randomUUID()).with(lan()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Idempotency-Key must be one UUID"));
        verifyNoInteractions(adjust);
    }

    @Test
    @DisplayName("each refusal of an adjust has its code: reused key and insufficient stock 409, busy 503 with Retry-After")
    void adjustCodes() throws Exception {
        when(adjust.adjust(any())).thenThrow(new IdempotencyKeyReusedException());
        mvc.perform(json(adjustPath, body("1", "")).with(lan())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));

        org.mockito.Mockito.reset(adjust);
        when(adjust.adjust(any())).thenThrow(new InsufficientStockException());
        mvc.perform(json(adjustPath, body("1", "")).with(lan())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INSUFFICIENT_STOCK"));

        org.mockito.Mockito.reset(adjust);
        // From a Spring Data repository, and as the EntityManager itself throws them.
        for (RuntimeException busy : List.of(new QueryTimeoutException("x", new SQLException("secret row", "57014")),
                new jakarta.persistence.QueryTimeoutException("x", new SQLException("secret row", "57014")),
                new org.hibernate.TransactionException("transaction timeout expired"))) {
            org.mockito.Mockito.reset(adjust);
            when(adjust.adjust(any())).thenThrow(busy);
            mvc.perform(json(adjustPath, body("1", "")).with(lan())).andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("STOCK_BUSY"))
                    .andExpect(content().string(not(containsString("secret row"))));
        }

        org.mockito.Mockito.reset(adjust);
        when(adjust.adjust(any())).thenThrow(new DataIntegrityViolationException("x", new SQLException("secret row", "23505")));
        mvc.perform(json(adjustPath, body("1", "")).with(lan())).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("Internal Server Error")).andExpect(jsonPath("$.code").doesNotExist());
    }
}
