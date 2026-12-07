package com.madhukoppu.orderpipeline.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import com.madhukoppu.orderpipeline.insight.OrderInsightGenerator;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;

/**
 * The core lesson: a non-deterministic step made idempotent by storing its result.
 * The same OrderPlaced delivered twice must call the model exactly once and leave
 * exactly one order-insights record, which the API then serves.
 */
class InsightIdempotencyIT extends AbstractEmulatorIT {

    /** The real (mock) generator, wrapped so its calls can be counted. */
    @MockitoSpyBean
    OrderInsightGenerator generator;

    @Test
    void sameMessageTwiceCallsTheModelOnceAndStoresOneInsight() {
        OrderPlacedEvent event = newEvent();

        send(event);
        send(event); // redelivery / producer retry

        eventually().until(() -> outcomeCount("processed") + outcomeCount("duplicate") == 2
                && messagesOnQueue() == 0);

        verify(generator, times(1)).generate(argThat(e -> e.orderId().equals(event.orderId())));
        assertThat(insightsTableSize()).isEqualTo(1);
        assertThat(insightCount("llm")).isEqualTo(1);
        assertThat(insightCount("reused")).isEqualTo(1);
        assertThat(insightCount("fallback")).isZero();
        assertThat(insightRecord(event.orderId()).orElseThrow().get("source").s()).isEqualTo("LLM");

        var response = http().get().uri("/orders/{id}/insight", event.orderId()).retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().get("riskLevel").asString()).isEqualTo("LOW");
        assertThat(response.getBody().get("model").asString()).isEqualTo("mock-deterministic-v1");
        assertThat(response.getBody().get("summary").asString().length()).isLessThanOrEqualTo(200);
    }

    @Test
    void insightIs404UntilTheOrderIsProcessed() {
        var response = http().get().uri("/orders/{id}/insight", "not-processed-yet").retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
