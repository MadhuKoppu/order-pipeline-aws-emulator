package com.madhukoppu.orderpipeline.consumer;

import com.madhukoppu.orderpipeline.infra.PipelineProperties;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.ReceiveMessageResponse;

/**
 * Long-polling SQS consumer on one background thread, written against the plain
 * SDK v2 client.
 *
 * <p>Why not Spring Cloud AWS {@code @SqsListener}? Its acknowledgement modes hide
 * the receive -> process -> delete sequence, and that sequence is exactly what this
 * project demonstrates (see {@link OrderEventProcessor}). With about 100 lines of
 * plain SDK code, the deletion point is explicit and there is no extra dependency
 * to keep in step with Spring Boot 4.2.
 *
 * <p>Graceful shutdown: {@link #stop()} stops new polls and waits for the current
 * one (up to WaitTimeSeconds) and its batch to finish. The Apache HTTP client's
 * blocking socket read cannot be interrupted, so the wait is bounded by
 * {@code shutdown-timeout}, which must exceed {@code wait-time-seconds}.
 */
@Component
public class OrderEventConsumer implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OrderEventConsumer.class);
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(30);

    private final SqsClient sqs;
    private final OrderEventProcessor processor;
    private final PipelineProperties.Consumer config;
    private final String queueName;
    private final MeterRegistry meters;

    private volatile boolean running;
    private volatile Thread worker;
    private String queueUrl;

    public OrderEventConsumer(SqsClient sqs, OrderEventProcessor processor,
                              PipelineProperties properties, MeterRegistry meters) {
        this.sqs = sqs;
        this.processor = processor;
        this.config = properties.consumer();
        this.queueName = properties.orderEventsQueue();
        this.meters = meters;
    }

    @Override
    public void start() {
        if (!config.enabled()) {
            log.info("Order event consumer disabled");
            return;
        }
        // Fail fast at startup if the queue does not exist.
        queueUrl = sqs.getQueueUrl(r -> r.queueName(queueName)).queueUrl();
        running = true;
        worker = Thread.ofPlatform().name("order-event-consumer").start(this::pollLoop);
        log.atInfo().setMessage("Order event consumer started")
                .addKeyValue("queueUrl", queueUrl)
                .addKeyValue("waitTimeSeconds", config.waitTimeSeconds())
                .addKeyValue("visibilityTimeoutSeconds", config.visibilityTimeoutSeconds())
                .log();
    }

    @Override
    public void stop() {
        running = false;
        Thread t = worker;
        if (t == null) {
            return;
        }
        try {
            t.join(config.shutdownTimeout());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (t.isAlive()) {
            log.warn("Order event consumer did not stop within {}; in-flight messages will be redelivered",
                    config.shutdownTimeout());
        } else {
            log.info("Order event consumer stopped");
        }
        worker = null;
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    private void pollLoop() {
        Duration backoff = Duration.ofSeconds(1);
        while (running) {
            try {
                ReceiveMessageResponse response = sqs.receiveMessage(r -> r
                        .queueUrl(queueUrl)
                        .maxNumberOfMessages(config.maxMessages())
                        .waitTimeSeconds(config.waitTimeSeconds())
                        .visibilityTimeout(config.visibilityTimeoutSeconds()));
                // Finish the whole batch even if stop() was called meanwhile:
                // these messages are already invisible to other consumers.
                response.messages().forEach(this::handle);
                backoff = Duration.ofSeconds(1);
            } catch (RuntimeException e) {
                if (!running) {
                    break;
                }
                log.atError().setMessage("Receive failed; backing off")
                        .addKeyValue("backoffMs", backoff.toMillis())
                        .setCause(e).log();
                if (!sleep(backoff)) {
                    break;
                }
                backoff = backoff.multipliedBy(2).compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : backoff.multipliedBy(2);
            }
        }
    }

    private void handle(Message message) {
        try {
            processor.process(message.messageId(), message.body());
            // Step 4: delete only after the receipt, insight and processed marker
            // are all durable (or the message was judged malformed).
            sqs.deleteMessage(r -> r.queueUrl(queueUrl).receiptHandle(message.receiptHandle()));
        } catch (RuntimeException e) {
            // Not deleted: SQS redelivers it after the visibility timeout, and the
            // idempotent processor finishes the job then.
            meters.counter("order.events", "outcome", "failed").increment();
            log.atWarn().setMessage("Order event processing failed; will be redelivered")
                    .addKeyValue("messageId", message.messageId())
                    .addKeyValue("visibilityTimeoutSeconds", config.visibilityTimeoutSeconds())
                    .setCause(e).log();
        }
    }

    private static boolean sleep(Duration d) {
        try {
            Thread.sleep(d);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
