package com.madhukoppu.orderpipeline.insight;

import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;

/**
 * Port: produces an insight for one order. Adapters: {@code MockInsightGenerator}
 * (default, deterministic), {@code LlmInsightGenerator} (Spring AI ChatClient) and
 * {@link FallbackInsightGenerator} (rules, used when the others fail).
 *
 * <p>Implementations may be slow, throw, or return invalid output. Callers go through
 * {@link OrderInsightService}, which applies the timeout, retry, validation and fallback.
 */
public interface OrderInsightGenerator {

    OrderInsight generate(OrderPlacedEvent event);
}
