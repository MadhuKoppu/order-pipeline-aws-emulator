package com.madhukoppu.orderpipeline.consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.madhukoppu.orderpipeline.domain.Order;
import com.madhukoppu.orderpipeline.domain.OrderLine;
import com.madhukoppu.orderpipeline.infra.ai.MockInsightGenerator;
import com.madhukoppu.orderpipeline.insight.FallbackInsightGenerator;
import com.madhukoppu.orderpipeline.insight.InMemoryOrderInsightStore;
import com.madhukoppu.orderpipeline.insight.OrderInsightService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** The idempotency rules, with in-memory stand-ins for S3, DynamoDB and the model. */
class OrderEventProcessorTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final FakeReceipts receipts = new FakeReceipts();
    private final FakeProcessedEvents processed = new FakeProcessedEvents();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final InMemoryOrderInsightStore insightStore = new InMemoryOrderInsightStore();
    private final AtomicInteger modelCalls = new AtomicInteger();
    private final MockInsightGenerator mock = new MockInsightGenerator(Clock.systemUTC(), Duration.ZERO);
    private final OrderInsightService insights = new OrderInsightService(
            e -> {
                modelCalls.incrementAndGet();
                return mock.generate(e);
            },
            new FallbackInsightGenerator(Clock.systemUTC()), insightStore, Duration.ofSeconds(2), 1, meters);
    private final OrderEventProcessor processor = new OrderEventProcessor(json, receipts, insights, processed, meters);

    @AfterEach
    void closeInsights() {
        insights.close();
    }

    private final Order order = Order.place("c-1", "USD",
            List.of(new OrderLine("SKU-1", 2, new BigDecimal("9.99"))), Instant.parse("2026-12-05T10:00:00Z"));
    private final String body = json.writeValueAsString(order.toPlacedEvent());

    @Test
    void firstDeliveryWritesReceiptThenMarksProcessed() {
        assertThat(processor.process("m1", body)).isEqualTo(Outcome.PROCESSED);

        assertThat(receipts.writes).extracting(Receipt::orderId).containsExactly(order.orderId());
        assertThat(processed.ids).containsExactly(order.orderId());
        assertThat(receipts.writes.getFirst().total()).isEqualByComparingTo("19.98");
        assertThat(insightStore.items).containsKey(order.orderId());
    }

    @Test
    void secondDeliveryIsADuplicateAndRewritesAnIdenticalReceipt() {
        processor.process("m1", body);
        assertThat(processor.process("m2", body)).isEqualTo(Outcome.DUPLICATE);

        // Same key, same content: the overwrite is harmless.
        assertThat(receipts.writes).hasSize(2);
        assertThat(receipts.writes.get(0)).isEqualTo(receipts.writes.get(1));
        assertThat(processed.ids).hasSize(1);
        assertThat(meters.counter("order.events", "outcome", "duplicate").count()).isEqualTo(1);
        // The model was asked once; the duplicate reused the stored insight.
        assertThat(modelCalls.get()).isEqualTo(1);
        assertThat(meters.counter("ai.insight.calls", "outcome", "reused").count()).isEqualTo(1);
    }

    @Test
    void crashAfterReceiptBeforeMarkerLeavesReceiptAndAllowsRetry() {
        processed.failNext = true;

        assertThatThrownBy(() -> processor.process("m1", body)).hasMessageContaining("simulated");
        // The receipt was written before the failure, so it is not lost...
        assertThat(receipts.writes).hasSize(1);
        // ...and the marker was not, so the redelivery is processed, not skipped.
        assertThat(processed.ids).isEmpty();

        assertThat(processor.process("m1-redelivered", body)).isEqualTo(Outcome.PROCESSED);
        assertThat(processed.ids).containsExactly(order.orderId());
        // The insight stored before the crash was reused, not regenerated.
        assertThat(modelCalls.get()).isEqualTo(1);
    }

    @Test
    void s3FailureDoesNotMarkProcessed() {
        receipts.failNext = true;

        assertThatThrownBy(() -> processor.process("m1", body)).hasMessageContaining("simulated");
        assertThat(processed.ids).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not json",
            "",
            "[]",
            "{\"type\":\"OrderPlaced\"}",
            "{\"type\":\"OrderCancelled\",\"orderId\":\"x\"}",
            "{\"type\":\"OrderPlaced\",\"orderId\":\"x\",\"total\":1,\"placedAt\":\"2026-12-05T10:00:00Z\","
                    + "\"lines\":[{\"sku\":\"A\",\"quantity\":0,\"unitPrice\":1}]}"
    })
    void malformedMessagesAreSkippedWithoutSideEffects(String malformed) {
        assertThat(processor.process("bad", malformed)).isEqualTo(Outcome.MALFORMED);

        assertThat(receipts.writes).isEmpty();
        assertThat(processed.ids).isEmpty();
        assertThat(modelCalls.get()).isZero();
    }

    @Test
    void modelFailureNeverBlocksTheReceiptOrTheMarker() {
        OrderInsightService broken = new OrderInsightService(e -> {
            throw new IllegalStateException("model down");
        }, new FallbackInsightGenerator(Clock.systemUTC()), insightStore, Duration.ofSeconds(1), 1, meters);
        OrderEventProcessor p = new OrderEventProcessor(json, receipts, broken, processed, meters);

        assertThat(p.process("m1", body)).isEqualTo(Outcome.PROCESSED);
        assertThat(receipts.writes).hasSize(1);
        assertThat(insightStore.items.get(order.orderId()).source().name()).isEqualTo("FALLBACK");
        broken.close();
    }

    private static final class FakeReceipts implements ReceiptStore {
        final List<Receipt> writes = new ArrayList<>();
        boolean failNext;

        @Override
        public void write(Receipt receipt) {
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("simulated S3 failure");
            }
            writes.add(receipt);
        }
    }

    private static final class FakeProcessedEvents implements ProcessedEventStore {
        final Set<String> ids = new HashSet<>();
        boolean failNext;

        @Override
        public boolean markProcessed(String orderId) {
            if (failNext) {
                failNext = false;
                throw new IllegalStateException("simulated crash before marker");
            }
            return ids.add(orderId);
        }
    }
}
