package com.madhukoppu.orderpipeline.consumer;

import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Idempotent handling of one OrderPlaced message. SQS is at-least-once: the same
 * message can arrive twice (redelivery after a visibility timeout, a crash before
 * DeleteMessage, or a producer retry), so every step must be safe to repeat.
 *
 * <p>The order of steps is the whole design:
 * <ol>
 *   <li><b>Write the receipt to S3</b> at a deterministic key. Repeating it
 *       overwrites the same object with the same bytes, so it is naturally
 *       idempotent.</li>
 *   <li><b>Record the orderId in processed-events</b> with a conditional write
 *       (attribute_not_exists). DynamoDB guarantees only one writer wins; a
 *       ConditionalCheckFailedException means a duplicate.</li>
 *   <li><b>Delete the message</b> (done by {@link OrderEventConsumer}) only after
 *       both succeed. A crash before this point just means redelivery, which
 *       steps 1 and 2 tolerate.</li>
 * </ol>
 *
 * <p><b>Why not mark "processed" first?</b> If we recorded the orderId and then
 * crashed before the S3 write, the redelivered message would be seen as a
 * duplicate and skipped, and the receipt would never be written. Marking first
 * turns at-least-once delivery into at-most-once processing. Writing the
 * idempotent side effect first, and the "done" marker last, keeps it
 * at-least-once with an effectively-once result.
 */
@Component
public class OrderEventProcessor {

    private static final Logger log = LoggerFactory.getLogger(OrderEventProcessor.class);

    private final JsonMapper json;
    private final ReceiptStore receipts;
    private final ProcessedEventStore processedEvents;
    private final MeterRegistry meters;

    public OrderEventProcessor(JsonMapper json, ReceiptStore receipts,
                               ProcessedEventStore processedEvents, MeterRegistry meters) {
        this.json = json;
        this.receipts = receipts;
        this.processedEvents = processedEvents;
        this.meters = meters;
    }

    /**
     * @throws RuntimeException if S3 or DynamoDB fails; the caller must then leave
     *                          the message on the queue so it is redelivered.
     */
    public Outcome process(String messageId, String body) {
        OrderPlacedEvent event = parse(messageId, body);
        if (event == null) {
            return count(Outcome.MALFORMED);
        }

        // Step 1: idempotent side effect first.
        receipts.write(Receipt.from(event));

        // Step 2: the "done" marker last. Only one delivery can win this write.
        boolean firstTime = processedEvents.markProcessed(event.orderId());

        if (firstTime) {
            log.atInfo().setMessage("Order event processed")
                    .addKeyValue("orderId", event.orderId())
                    .addKeyValue("messageId", messageId)
                    .log();
            return count(Outcome.PROCESSED);
        }
        log.atInfo().setMessage("Duplicate order event skipped")
                .addKeyValue("orderId", event.orderId())
                .addKeyValue("messageId", messageId)
                .log();
        return count(Outcome.DUPLICATE);
    }

    /** Returns null (and logs why) for anything that is not a usable OrderPlaced event. */
    private OrderPlacedEvent parse(String messageId, String body) {
        try {
            OrderPlacedEvent event = json.readValue(body, OrderPlacedEvent.class);
            String problem = validate(event);
            if (problem == null) {
                return event;
            }
            logMalformed(messageId, body, problem);
        } catch (JacksonException e) {
            // Includes domain constructor failures (e.g. quantity <= 0) wrapped by Jackson.
            logMalformed(messageId, body, e.getOriginalMessage());
        }
        return null;
    }

    private static String validate(OrderPlacedEvent event) {
        if (event == null) {
            return "empty body";
        }
        if (!OrderPlacedEvent.TYPE.equals(event.type())) {
            return "unsupported type " + event.type();
        }
        if (event.orderId() == null || event.orderId().isBlank()) {
            return "missing orderId";
        }
        if (event.lines() == null || event.lines().isEmpty() || event.total() == null || event.placedAt() == null) {
            return "missing order fields";
        }
        return null;
    }

    private static void logMalformed(String messageId, String body, String reason) {
        String excerpt = body == null ? "" : body.substring(0, Math.min(body.length(), 200));
        log.atWarn().setMessage("Malformed order event skipped")
                .addKeyValue("messageId", messageId)
                .addKeyValue("reason", reason)
                .addKeyValue("bodyExcerpt", excerpt)
                .log();
    }

    private Outcome count(Outcome outcome) {
        meters.counter("order.events", "outcome", outcome.name().toLowerCase()).increment();
        return outcome;
    }
}
