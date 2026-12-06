package com.madhukoppu.orderpipeline.consumer;

import com.madhukoppu.orderpipeline.domain.OrderLine;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The receipt written to S3. Every field comes from the event, never from "now",
 * so writing it twice produces byte-identical objects. That is what makes the
 * overwrite on a redelivered message harmless.
 */
public record Receipt(
        String orderId,
        String customerId,
        String currency,
        List<OrderLine> lines,
        BigDecimal total,
        Instant placedAt) {

    public static Receipt from(OrderPlacedEvent event) {
        return new Receipt(event.orderId(), event.customerId(), event.currency(),
                event.lines(), event.total(), event.placedAt());
    }

    /** Deterministic key: one object per order, whatever the number of deliveries. */
    public static String keyFor(String orderId) {
        return "receipts/" + orderId + ".json";
    }
}
