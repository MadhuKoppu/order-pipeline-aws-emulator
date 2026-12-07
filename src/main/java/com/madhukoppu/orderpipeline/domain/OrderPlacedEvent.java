package com.madhukoppu.orderpipeline.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The message published to SQS when an order is placed. orderId doubles as the
 * idempotency key: one order produces at most one receipt, however many times
 * this event is delivered.
 *
 * <p>customerNote is optional (null when absent) and was added without bumping
 * {@link #VERSION}: an additive, nullable field is backward compatible for readers.
 */
public record OrderPlacedEvent(
        String type,
        int version,
        String orderId,
        String customerId,
        String currency,
        List<OrderLine> lines,
        BigDecimal total,
        Instant placedAt,
        String customerNote) {

    public static final String TYPE = "OrderPlaced";
    public static final int VERSION = 1;
}
