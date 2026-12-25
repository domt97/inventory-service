package com.dotran.oms.inventory.infrastructure.rest.internal;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.inventory.application.usecase.inventory.GetAvailabilityUseCase;
import com.dotran.oms.inventory.infrastructure.rest.dto.request.AvailabilityRequest;
import com.dotran.oms.inventory.infrastructure.rest.dto.response.AvailabilityResponse;
import com.dotran.oms.inventory.infrastructure.rest.mapper.AvailabilityRestMapper;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal endpoint for cart-service (ADR 0011): not in the public OpenAPI, not routed by oms-gateway. The caller needs a
 * service token of a client named for this path in {@code app.security.internal-access}. {@code POST} because of the
 * list; read-only.
 * Answers: 200, also when a code is not found; 400 (the request's limits, {@link AvailabilityRequest}); 401 (no valid service
 * token); 403 (a client that is not named); 503 + {@code Retry-After}: {@code AVAILABILITY_BUSY} (too many of these reads at
 * once), {@code STOCK_BUSY} (the query was cut off, or its connection died); 503 {@code AUTH_UNAVAILABLE} (no signing key loaded).
 */
@Hidden
@WebAdapter
@RestController
@RequestMapping("/internal/v1/inventory/availability")
@RequiredArgsConstructor
public class AvailabilityInternalController {

    private final GetAvailabilityUseCase getAvailabilityUseCase;
    private final AvailabilityRestMapper restMapper;

    @PostMapping
    public AvailabilityResponse availability(@RequestBody @Valid AvailabilityRequest request) {
        return restMapper.toResponse(getAvailabilityUseCase.get(restMapper.toCmd(request)));
    }
}
