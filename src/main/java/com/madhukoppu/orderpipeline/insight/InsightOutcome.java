package com.madhukoppu.orderpipeline.insight;

/** What happened when the processor asked for an order's insight. Used as a metric tag. */
public enum InsightOutcome {
    /** Generated now by the configured model (or mock) and stored. */
    LLM,
    /** The model failed, timed out or returned invalid output; the rule-based insight was stored. */
    FALLBACK,
    /** An insight was already stored (a redelivery, or a concurrent delivery won the write) and was reused. */
    REUSED
}
