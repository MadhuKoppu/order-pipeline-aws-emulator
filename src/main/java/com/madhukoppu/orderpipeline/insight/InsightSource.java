package com.madhukoppu.orderpipeline.insight;

/** Who produced an insight: the configured model (LLM, including the mock), or the rule-based fallback. */
public enum InsightSource {
    LLM, FALLBACK
}
