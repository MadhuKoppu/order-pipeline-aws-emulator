package com.madhukoppu.orderpipeline.insight;

import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Makes a non-deterministic step idempotent: generate an order's insight at most once
 * (per successful write), and reuse the stored result on every redelivery.
 *
 * <ol>
 *   <li><b>Look up</b> the stored insight. If there is one, reuse it: no model call.</li>
 *   <li><b>Generate</b> it otherwise: the primary generator with a timeout and one retry,
 *       then validation; on timeout, error or invalid output, the rule-based fallback.
 *       This step never throws, so the AI can never block the pipeline.</li>
 *   <li><b>Save</b> it with a conditional write. If another delivery saved one first,
 *       re-read and use the winner's, so every reader sees the same insight.</li>
 * </ol>
 *
 * <p>Why store it at all? The S3 receipt is idempotent because the same event always
 * produces the same bytes. An LLM breaks that: a redelivery would make a second paid
 * call and could return a different risk level for the same order. Storing the first
 * answer turns "same input, same output" from a property of the function into a
 * property of the system.
 *
 * <p>Store failures (DynamoDB down) do throw: like an S3 failure, they leave the message
 * on the queue for redelivery.
 */
public class OrderInsightService implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(OrderInsightService.class);

    public record Result(OrderInsight insight, InsightOutcome outcome) {
    }

    private final OrderInsightGenerator primary;
    private final OrderInsightGenerator fallback;
    private final OrderInsightStore store;
    private final Duration timeout;
    private final int maxRetries;
    private final MeterRegistry meters;
    /** Virtual threads: a call stuck past its timeout costs almost nothing while it drains. */
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public OrderInsightService(OrderInsightGenerator primary, OrderInsightGenerator fallback,
                               OrderInsightStore store, Duration timeout, int maxRetries, MeterRegistry meters) {
        this.primary = primary;
        this.fallback = fallback;
        this.store = store;
        this.timeout = timeout;
        this.maxRetries = maxRetries;
        this.meters = meters;
    }

    public Result ensureInsight(OrderPlacedEvent event) {
        String orderId = event.orderId();

        // 1. Reuse: a redelivered message must not trigger a second model call.
        Optional<OrderInsight> existing = store.find(orderId);
        if (existing.isPresent()) {
            count(InsightOutcome.REUSED);
            log.atInfo().setMessage("Order insight reused").addKeyValue("orderId", orderId).log();
            return new Result(existing.get(), InsightOutcome.REUSED);
        }

        // 2. Generate (never throws).
        Result generated = generate(event);

        // 3. Conditional write; the loser of a race adopts the winner's insight.
        if (store.saveIfAbsent(generated.insight())) {
            return generated;
        }
        meters.counter("ai.insight.race.lost").increment();
        OrderInsight winner = store.find(orderId).orElseThrow(() ->
                new IllegalStateException("insight write lost a race but no insight is stored for " + orderId));
        log.atInfo().setMessage("Order insight race lost; using the stored insight")
                .addKeyValue("orderId", orderId)
                .addKeyValue("discardedSource", generated.insight().source())
                .log();
        return new Result(winner, InsightOutcome.REUSED);
    }

    private Result generate(OrderPlacedEvent event) {
        Timer.Sample sample = Timer.start(meters);
        String failure = null;
        int attempts = 1 + maxRetries;
        for (int attempt = 1; attempt <= attempts; attempt++) {
            try {
                OrderInsight insight = InsightValidator.validate(callWithTimeout(event), event.orderId());
                stop(sample, InsightOutcome.LLM);
                count(InsightOutcome.LLM);
                log.atInfo().setMessage("Order insight generated")
                        .addKeyValue("orderId", event.orderId())
                        .addKeyValue("model", insight.model())
                        .addKeyValue("riskLevel", insight.riskLevel())
                        .addKeyValue("attempt", attempt)
                        .log();
                return new Result(insight, InsightOutcome.LLM);
            } catch (TimeoutException e) {
                failure = "timeout";
            } catch (InvalidInsightException e) {
                // Not retried: the same prompt is likely to produce the same kind of answer.
                failure = "invalid_output";
                logAttemptFailed(event, attempt, failure, e.getMessage());
                break;
            } catch (RuntimeException e) {
                failure = "error";
                logAttemptFailed(event, attempt, failure, e.getClass().getSimpleName());
                continue;
            }
            logAttemptFailed(event, attempt, failure, "no answer within " + timeout.toMillis() + "ms");
        }

        OrderInsight insight = fallback.generate(event);
        stop(sample, InsightOutcome.FALLBACK);
        count(InsightOutcome.FALLBACK);
        meters.counter("ai.insight.fallback", "reason", failure).increment();
        log.atWarn().setMessage("Order insight fell back to rules")
                .addKeyValue("orderId", event.orderId())
                .addKeyValue("reason", failure)
                .addKeyValue("riskLevel", insight.riskLevel())
                .log();
        return new Result(insight, InsightOutcome.FALLBACK);
    }

    private OrderInsight callWithTimeout(OrderPlacedEvent event) throws TimeoutException {
        Future<OrderInsight> future = executor.submit(() -> primary.generate(event));
        try {
            return future.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            throw e;
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the model", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(e.getCause());
        }
    }

    /** Logs ids, outcome and error type only. Prompts and order contents never reach the logs. */
    private static void logAttemptFailed(OrderPlacedEvent event, int attempt, String reason, String detail) {
        log.atWarn().setMessage("Order insight attempt failed")
                .addKeyValue("orderId", event.orderId())
                .addKeyValue("attempt", attempt)
                .addKeyValue("reason", reason)
                .addKeyValue("detail", detail)
                .log();
    }

    private void count(InsightOutcome outcome) {
        meters.counter("ai.insight.calls", "outcome", outcome.name().toLowerCase()).increment();
    }

    private void stop(Timer.Sample sample, InsightOutcome outcome) {
        sample.stop(meters.timer("ai.insight.latency", "outcome", outcome.name().toLowerCase()));
    }

    /** Abandons calls still running past their timeout instead of waiting for them. */
    @Override
    public void close() {
        executor.shutdownNow();
    }
}
