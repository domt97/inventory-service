package com.dotran.oms.inventory.infrastructure.rest.dto.request;

import com.dotran.oms.inventory.domain.enums.StockMovementType;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.util.UUID;

/** Body of the old adjust path, which names the merchant and store itself; removed with it once the Seller Centre has moved. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AdjustStockRequest {

    @NotNull
    private UUID merchantId;

    @NotNull
    private UUID storeId;

    /**
     * Whole units. A BigDecimal on purpose: Jackson would cut 2.7 to 2 in an integer field before it could be refused, and a
     * plain conversion of a too large number would wrap around.
     */
    @NotNull
    @Positive
    @Digits(integer = 18, fraction = 0)
    // @Digits alone lets an exponent near the int limit through: its digit count overflows.
    @DecimalMax("999999999999999999")
    private BigDecimal quantity;

    @NotNull
    private StockMovementType movementType;

    /** At most the column's width; no NUL character and no half surrogate pair, which cannot be stored as sent. */
    @Size(max = 50)
    @Pattern(regexp = "[^\\x00\\p{Cs}]*", message = "must contain only characters that can be stored")
    private String referenceType;

    private UUID referenceId;

    @Size(max = 255)
    @Pattern(regexp = "[^\\x00\\p{Cs}]*", message = "must contain only characters that can be stored")
    private String reason;
}
