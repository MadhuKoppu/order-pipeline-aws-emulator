package com.madhukoppu.orderpipeline.insight;

import static org.assertj.core.api.Assertions.assertThat;

import com.madhukoppu.orderpipeline.domain.Order;
import com.madhukoppu.orderpipeline.domain.OrderLine;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class FallbackInsightGeneratorTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneOffset.UTC);
    private final FallbackInsightGenerator rules = new FallbackInsightGenerator(CLOCK);

    private OrderInsight assess(int quantity, String unitPrice, String note) {
        var event = Order.place("c", "USD", List.of(new OrderLine("A", quantity, new BigDecimal(unitPrice))),
                CLOCK.instant(), note).toPlacedEvent();
        OrderInsight insight = rules.generate(event);
        // Whatever the input, the fallback must always pass validation.
        InsightValidator.validate(insight, event.orderId());
        return insight;
    }

    @Test
    void smallOrderIsLowRisk() {
        OrderInsight insight = assess(1, "20.00", null);
        assertThat(insight.riskLevel()).isEqualTo(RiskLevel.LOW);
        assertThat(insight.source()).isEqualTo(InsightSource.FALLBACK);
        assertThat(insight.model()).isEqualTo("rules-v1");
    }

    @Test
    void valueThresholdsDriveRisk() {
        assertThat(assess(1, "250.00", null).riskLevel()).isEqualTo(RiskLevel.MEDIUM);
        assertThat(assess(2, "500.00", null).riskLevel()).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void bulkQuantityAndNotesAddReasons() {
        OrderInsight insight = assess(60, "1.00", "please ship fast");
        assertThat(insight.riskLevel()).isEqualTo(RiskLevel.MEDIUM);
        assertThat(insight.reasons()).hasSize(3)
                .anyMatch(r -> r.startsWith("Bulk quantity"))
                .anyMatch(r -> r.startsWith("Customer note present"));
    }

    @Test
    void summaryStaysWithinLimitForHugeTotals() {
        assertThat(assess(1000, "9999999999.99", "n").summary()).hasSizeLessThanOrEqualTo(200);
    }
}
