package com.madhukoppu.orderpipeline.infra.ai;

import com.madhukoppu.orderpipeline.domain.OrderLine;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import com.madhukoppu.orderpipeline.insight.InsightSource;
import com.madhukoppu.orderpipeline.insight.OrderInsight;
import com.madhukoppu.orderpipeline.insight.OrderInsightGenerator;
import com.madhukoppu.orderpipeline.insight.RiskLevel;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Default generator (AI_PROVIDER=mock): stands in for the model, so the app, the tests
 * and the demo run with no API key and no network. Same order in, same insight out
 * (apart from createdAt).
 *
 * <p>{@code latency} simulates a slow model, to exercise the timeout path.
 */
public class MockInsightGenerator implements OrderInsightGenerator {

    public static final String MODEL = "mock-deterministic-v1";

    private final Clock clock;
    private final Duration latency;

    public MockInsightGenerator(Clock clock, Duration latency) {
        this.clock = clock;
        this.latency = latency;
    }

    @Override
    public OrderInsight generate(OrderPlacedEvent event) {
        if (!latency.isZero()) {
            try {
                Thread.sleep(latency);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("mock model interrupted", e);
            }
        }
        int items = event.lines().stream().mapToInt(OrderLine::quantity).sum();
        RiskLevel risk = event.total().compareTo(new BigDecimal("1000")) >= 0 ? RiskLevel.HIGH
                : event.total().compareTo(new BigDecimal("250")) >= 0 ? RiskLevel.MEDIUM
                : RiskLevel.LOW;

        List<String> reasons = new ArrayList<>();
        reasons.add("Total " + event.total().toPlainString() + " " + event.currency());
        reasons.add(event.lines().size() + " line(s), " + items + " item(s)");
        if (event.customerNote() != null && !event.customerNote().isBlank()) {
            reasons.add("Customer note attached");
        }
        String summary = "Mock assessment: " + risk + " risk for " + items + " item(s) totalling "
                + event.total().toPlainString() + " " + event.currency() + ".";
        return new OrderInsight(event.orderId(), risk, reasons, summary, InsightSource.LLM, MODEL, clock.instant());
    }
}
