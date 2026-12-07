package com.madhukoppu.orderpipeline.insight;

import com.madhukoppu.orderpipeline.domain.OrderLine;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

/**
 * Rule-based insight used when the model times out, fails, or returns invalid output.
 * Fast, local and always valid, so the pipeline never waits on, or fails because of,
 * the AI step.
 */
public class FallbackInsightGenerator implements OrderInsightGenerator {

    public static final String MODEL = "rules-v1";

    static final BigDecimal HIGH_TOTAL = new BigDecimal("1000");
    static final BigDecimal MEDIUM_TOTAL = new BigDecimal("250");
    static final int BULK_QUANTITY = 50;

    private final Clock clock;

    public FallbackInsightGenerator(Clock clock) {
        this.clock = clock;
    }

    @Override
    public OrderInsight generate(OrderPlacedEvent event) {
        int items = event.lines().stream().mapToInt(OrderLine::quantity).sum();
        int maxLineQuantity = event.lines().stream().mapToInt(OrderLine::quantity).max().orElse(0);
        boolean hasNote = event.customerNote() != null && !event.customerNote().isBlank();

        List<String> reasons = new ArrayList<>();
        RiskLevel risk = RiskLevel.LOW;
        if (event.total().compareTo(HIGH_TOTAL) >= 0) {
            risk = RiskLevel.HIGH;
            reasons.add("High order value: " + event.total().toPlainString() + " " + event.currency());
        } else if (event.total().compareTo(MEDIUM_TOTAL) >= 0) {
            risk = RiskLevel.MEDIUM;
            reasons.add("Elevated order value: " + event.total().toPlainString() + " " + event.currency());
        } else {
            reasons.add("Order value within normal range");
        }
        if (maxLineQuantity >= BULK_QUANTITY) {
            risk = max(risk, RiskLevel.MEDIUM);
            reasons.add("Bulk quantity on one line: " + maxLineQuantity);
        }
        if (hasNote) {
            reasons.add("Customer note present; review it manually");
        }

        String summary = "Rule-based check (model unavailable): " + risk + " risk, "
                + items + " item(s), " + event.total().toPlainString() + " " + event.currency() + ".";
        return new OrderInsight(event.orderId(), risk, reasons.subList(0, Math.min(3, reasons.size())),
                summary, InsightSource.FALLBACK, MODEL, clock.instant());
    }

    private static RiskLevel max(RiskLevel a, RiskLevel b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}
