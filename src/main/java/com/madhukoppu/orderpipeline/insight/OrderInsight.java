package com.madhukoppu.orderpipeline.insight;

import java.time.Instant;
import java.util.List;

/**
 * A short risk assessment of one order.
 *
 * <p>Unlike the S3 receipt this is NOT deterministic: an LLM can answer the same
 * prompt differently each time. That is why it is generated once, stored in the
 * order-insights table, and reused on every redelivery (see {@link OrderInsightService}).
 *
 * @param reasons 1 to {@value InsightValidator#MAX_REASONS} short reasons
 * @param summary at most {@value InsightValidator#MAX_SUMMARY_LENGTH} characters
 * @param model   the model that produced it, e.g. "qwen2.5:1.5b" or "rules-v1"
 */
public record OrderInsight(
        String orderId,
        RiskLevel riskLevel,
        List<String> reasons,
        String summary,
        InsightSource source,
        String model,
        Instant createdAt) {

    public OrderInsight {
        reasons = reasons == null ? null : List.copyOf(reasons);
    }
}
