package com.madhukoppu.orderpipeline.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The message published to SQS when an order is placed. orderId doubles as the
 * idempotency key: one order produces at most one receipt, however many times
 * this event is delivered.
 */
public record OrderPlacedEvent(
        String type,
        int version,
        String orderId,
        String customerId,
        String currency,
        List<OrderLine> lines,
        BigDecimal total,
        Instant placedAt) {

    public static final String TYPE = "OrderPlaced";
    public static final int VERSION = 1;
}
