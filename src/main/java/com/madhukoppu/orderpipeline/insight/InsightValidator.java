package com.madhukoppu.orderpipeline.insight;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Checks model output before it is stored or shown. The model's answer is treated as
 * untrusted, just like the order data that went into the prompt: a prompt injection
 * that gets past the system prompt must still produce something inside these bounds.
 */
public final class InsightValidator {

    public static final int MAX_REASONS = 3;
    public static final int MAX_REASON_LENGTH = 120;
    public static final int MAX_SUMMARY_LENGTH = 200;

    /** Links, markup and control characters have no place in a risk summary. */
    private static final Pattern UNSAFE = Pattern.compile("(?i)https?://|www\\.|<[a-z/!]|\\p{Cntrl}");

    private InsightValidator() {
    }

    /**
     * @throws InvalidInsightException describing the first problem found
     */
    public static OrderInsight validate(OrderInsight insight, String expectedOrderId) {
        if (insight == null) {
            throw new InvalidInsightException("no insight returned");
        }
        if (!expectedOrderId.equals(insight.orderId())) {
            throw new InvalidInsightException("insight is for a different order");
        }
        if (insight.riskLevel() == null) {
            throw new InvalidInsightException("riskLevel missing or not one of LOW, MEDIUM, HIGH");
        }
        if (insight.source() == null || insight.model() == null || insight.createdAt() == null) {
            throw new InvalidInsightException("source, model or createdAt missing");
        }
        List<String> reasons = insight.reasons();
        if (reasons == null || reasons.isEmpty() || reasons.size() > MAX_REASONS) {
            throw new InvalidInsightException("expected 1 to " + MAX_REASONS + " reasons");
        }
        for (String reason : reasons) {
            checkText("reason", reason, MAX_REASON_LENGTH);
        }
        checkText("summary", insight.summary(), MAX_SUMMARY_LENGTH);
        return insight;
    }

    private static void checkText(String field, String value, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new InvalidInsightException(field + " is blank");
        }
        if (value.length() > maxLength) {
            throw new InvalidInsightException(field + " longer than " + maxLength + " characters");
        }
        if (UNSAFE.matcher(value).find()) {
            throw new InvalidInsightException(field + " contains a link, markup or control characters");
        }
    }
}
