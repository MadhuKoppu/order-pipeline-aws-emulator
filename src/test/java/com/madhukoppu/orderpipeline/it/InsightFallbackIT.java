package com.madhukoppu.orderpipeline.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import com.madhukoppu.orderpipeline.insight.OrderInsightGenerator;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * A model that never answers in time must not block the pipeline: the receipt is
 * written, a FALLBACK insight is stored, the order is marked processed and the
 * message is deleted, all without a single "failed" outcome.
 */
@TestPropertySource(properties = "pipeline.ai.timeout=300ms")
class InsightFallbackIT extends AbstractEmulatorIT {

    @MockitoBean
    OrderInsightGenerator generator;

    @Test
    void hangingModelStillProducesReceiptAndFallbackInsight() {
        when(generator.generate(any())).thenAnswer(invocation -> {
            Thread.sleep(10_000); // far beyond the 300ms timeout; interrupted on cancel
            throw new AssertionError("should have timed out");
        });
        OrderPlacedEvent event = newEvent();

        send(event);

        eventually().until(() -> processedRecord(event.orderId()).isPresent() && messagesOnQueue() == 0);

        assertThat(receipt(event.orderId())).isPresent();
        var insight = insightRecord(event.orderId()).orElseThrow();
        assertThat(insight.get("source").s()).isEqualTo("FALLBACK");
        assertThat(insight.get("model").s()).isEqualTo("rules-v1");
        assertThat(insightCount("fallback")).isEqualTo(1);
        assertThat(meters.find("ai.insight.fallback").tag("reason", "timeout").counter().count()).isEqualTo(1);
        assertThat(outcomeCount("processed")).isEqualTo(1);
        assertThat(outcomeCount("failed")).isZero();

        // Two 300ms attempts, then the fallback: well under the 2s visibility timeout.
        Timer latency = meters.find("ai.insight.latency").tag("outcome", "fallback").timer();
        assertThat(latency.totalTime(java.util.concurrent.TimeUnit.MILLISECONDS)).isBetween(600.0, 2000.0);
    }
}
