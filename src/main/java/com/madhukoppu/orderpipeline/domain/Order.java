package com.madhukoppu.orderpipeline.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

public record Order(
        String orderId,
        String customerId,
        String currency,
        List<OrderLine> lines,
        BigDecimal total,
        Instant placedAt,
        String customerNote) {

    public Order {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(customerId, "customerId");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(total, "total");
        Objects.requireNonNull(placedAt, "placedAt");
        if (lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("an order needs at least one line");
        }
        lines = List.copyOf(lines);
    }

    /** Creates a new order with a fresh id; the total is always derived from the lines. */
    public static Order place(String customerId, String currency, List<OrderLine> lines, Instant now) {
        return place(customerId, currency, lines, now, null);
    }

    /** As {@link #place(String, String, List, Instant)}, with an optional customer note (may be null). */
    public static Order place(String customerId, String currency, List<OrderLine> lines, Instant now,
                              String customerNote) {
        BigDecimal total = lines.stream()
                .map(OrderLine::lineTotal)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
        return new Order(UUID.randomUUID().toString(), customerId, currency, lines, total, now, customerNote);
    }

    public OrderPlacedEvent toPlacedEvent() {
        return new OrderPlacedEvent(OrderPlacedEvent.TYPE, OrderPlacedEvent.VERSION,
                orderId, customerId, currency, lines, total, placedAt, customerNote);
    }
}
