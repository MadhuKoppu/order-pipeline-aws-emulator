package com.madhukoppu.orderpipeline.api;

import com.madhukoppu.orderpipeline.domain.OrderLine;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

public record CreateOrderRequest(
        @NotBlank @Size(max = 64) String customerId,
        @NotNull @Pattern(regexp = "[A-Z]{3}", message = "must be an ISO 4217 code such as USD") String currency,
        @NotEmpty @Size(max = 100) List<@Valid @NotNull Line> lines,
        /* Optional free text from the customer. Untrusted: it reaches the LLM prompt. */
        @Size(max = 500) String customerNote) {

    public record Line(
            @NotBlank @Size(max = 64) String sku,
            @Positive @Max(1000) int quantity,
            @NotNull @DecimalMin(value = "0.01") @Digits(integer = 10, fraction = 2) BigDecimal unitPrice) {

        OrderLine toDomain() {
            return new OrderLine(sku, quantity, unitPrice);
        }
    }

    List<OrderLine> domainLines() {
        return lines.stream().map(Line::toDomain).toList();
    }
}
