package com.madhukoppu.orderpipeline.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.madhukoppu.orderpipeline.consumer.Receipt;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import org.junit.jupiter.api.Test;

/**
 * Test 3 (headline): SQS is at-least-once, so the same OrderPlaced can arrive
 * twice. Two deliveries must still produce exactly one receipt and one
 * processed-events record.
 */
class DuplicateMessageIT extends AbstractEmulatorIT {

    @Test
    void sameMessageTwiceYieldsOneReceiptAndOneProcessedRecord() {
        OrderPlacedEvent event = newEvent();

        send(event);
        send(event); // a producer retry / redelivery: identical body, different SQS message

        eventually().until(() -> outcomeCount("processed") + outcomeCount("duplicate") == 2
                && messagesOnQueue() == 0);

        assertThat(outcomeCount("processed")).isEqualTo(1);
        assertThat(outcomeCount("duplicate")).isEqualTo(1);
        assertThat(receiptKeys(event.orderId())).containsExactly(Receipt.keyFor(event.orderId()));
        // The table is unique to this test class, so a scan counts only our records.
        assertThat(processedEventsTableSize()).isEqualTo(1);
        assertThat(processedRecord(event.orderId())).isPresent();
    }
}
