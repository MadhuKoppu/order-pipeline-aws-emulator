package com.madhukoppu.orderpipeline.insight;

import static org.assertj.core.api.Assertions.assertThat;

import com.madhukoppu.orderpipeline.domain.Order;
import com.madhukoppu.orderpipeline.domain.OrderLine;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Timeout, retry, validation, fallback and reuse, with no Spring and no network. */
class OrderInsightServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-06T10:00:00Z"), ZoneOffset.UTC);
    private static final Duration TIMEOUT = Duration.ofMillis(100);

    private final OrderPlacedEvent event = Order.place("c-1", "USD",
            List.of(new OrderLine("SKU-1", 2, new BigDecimal("9.99"))), CLOCK.instant()).toPlacedEvent();
    private final InMemoryOrderInsightStore store = new InMemoryOrderInsightStore();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AtomicInteger calls = new AtomicInteger();
    private OrderInsightService service;

    @AfterEach
    void close() {
        if (service != null) {
            service.close();
        }
    }

    private OrderInsightService serviceWith(OrderInsightGenerator primary) {
        OrderInsightGenerator counting = e -> {
            calls.incrementAndGet();
            return primary.generate(e);
        };
        service = new OrderInsightService(counting, new FallbackInsightGenerator(CLOCK), store, TIMEOUT, 1, meters);
        return service;
    }

    private static OrderInsight valid(OrderPlacedEvent e) {
        return new OrderInsight(e.orderId(), RiskLevel.LOW, List.of("Small basket"), "Low risk order.",
                InsightSource.LLM, "test-model", CLOCK.instant());
    }

    private double calls(String outcome) {
        return meters.counter("ai.insight.calls", "outcome", outcome).count();
    }

    @Test
    void validModelAnswerIsStoredWithSourceLlm() {
        var result = serviceWith(OrderInsightServiceTest::valid).ensureInsight(event);

        assertThat(result.outcome()).isEqualTo(InsightOutcome.LLM);
        assertThat(result.insight().source()).isEqualTo(InsightSource.LLM);
        assertThat(store.items).containsKey(event.orderId());
        assertThat(calls(InsightOutcome.LLM.name().toLowerCase())).isEqualTo(1);
        assertThat(meters.timer("ai.insight.latency", "outcome", "llm").count()).isEqualTo(1);
    }

    @Test
    void fallsBackOnTimeoutAfterOneRetry() {
        var result = serviceWith(e -> {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return valid(e);
        }).ensureInsight(event);

        assertThat(result.outcome()).isEqualTo(InsightOutcome.FALLBACK);
        assertThat(result.insight().source()).isEqualTo(InsightSource.FALLBACK);
        assertThat(result.insight().model()).isEqualTo(FallbackInsightGenerator.MODEL);
        assertThat(calls.get()).as("first attempt + 1 retry").isEqualTo(2);
        assertThat(meters.counter("ai.insight.fallback", "reason", "timeout").count()).isEqualTo(1);
        assertThat(store.items.get(event.orderId()).source()).isEqualTo(InsightSource.FALLBACK);
    }

    @Test
    void fallsBackOnErrorAfterOneRetry() {
        var result = serviceWith(e -> {
            throw new IllegalStateException("provider returned 503");
        }).ensureInsight(event);

        assertThat(result.insight().source()).isEqualTo(InsightSource.FALLBACK);
        assertThat(calls.get()).isEqualTo(2);
        assertThat(meters.counter("ai.insight.fallback", "reason", "error").count()).isEqualTo(1);
    }

    @Test
    void retrySucceedsAfterOneError() {
        var result = serviceWith(e -> {
            if (calls.get() == 1) {
                throw new IllegalStateException("transient");
            }
            return valid(e);
        }).ensureInsight(event);

        assertThat(result.outcome()).isEqualTo(InsightOutcome.LLM);
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void fallsBackOnInvalidOutputWithoutRetrying() {
        var result = serviceWith(e -> new OrderInsight(e.orderId(), RiskLevel.HIGH,
                List.of("a", "b", "c", "d"), "Too many reasons.", InsightSource.LLM, "m", CLOCK.instant()))
                .ensureInsight(event);

        assertThat(result.insight().source()).isEqualTo(InsightSource.FALLBACK);
        assertThat(calls.get()).as("invalid output is not retried").isEqualTo(1);
        assertThat(meters.counter("ai.insight.fallback", "reason", "invalid_output").count()).isEqualTo(1);
    }

    @Test
    void fallsBackWhenTheModelThrowsInvalidInsight() {
        var result = serviceWith(e -> {
            throw new InvalidInsightException("model output is not the expected JSON shape");
        }).ensureInsight(event);

        assertThat(result.insight().source()).isEqualTo(InsightSource.FALLBACK);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void storedInsightIsReusedWithoutCallingTheModel() {
        OrderInsightService s = serviceWith(OrderInsightServiceTest::valid);
        OrderInsight first = s.ensureInsight(event).insight();

        var second = s.ensureInsight(event);
        var third = s.ensureInsight(event);

        assertThat(calls.get()).isEqualTo(1);
        assertThat(second.outcome()).isEqualTo(InsightOutcome.REUSED);
        assertThat(third.insight()).isEqualTo(first);
        assertThat(calls("reused")).isEqualTo(2);
    }

    @Test
    void raceLoserAdoptsTheWinnersInsight() {
        OrderInsight winner = new OrderInsight(event.orderId(), RiskLevel.MEDIUM, List.of("Winner"),
                "Stored by the other consumer.", InsightSource.LLM, "winner-model", CLOCK.instant());
        // Empty on the first look-up, then another consumer's write lands before ours.
        OrderInsightStore racing = new InMemoryOrderInsightStore() {
            private boolean looked;

            @Override
            public Optional<OrderInsight> find(String orderId) {
                if (!looked) {
                    looked = true;
                    items.put(orderId, winner);
                    return Optional.empty();
                }
                return super.find(orderId);
            }
        };
        service = new OrderInsightService(OrderInsightServiceTest::valid, new FallbackInsightGenerator(CLOCK),
                racing, TIMEOUT, 1, meters);

        var result = service.ensureInsight(event);

        assertThat(result.outcome()).isEqualTo(InsightOutcome.REUSED);
        assertThat(result.insight()).isEqualTo(winner);
        assertThat(meters.counter("ai.insight.race.lost").count()).isEqualTo(1);
    }
}
