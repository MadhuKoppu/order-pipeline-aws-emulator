package com.madhukoppu.orderpipeline.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.madhukoppu.orderpipeline.consumer.OrderEventConsumer;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Test 5: malformed messages are skipped and the consumer keeps processing valid ones. */
class MalformedMessageIT extends AbstractEmulatorIT {

    @Autowired
    OrderEventConsumer consumer;

    @Test
    void malformedMessagesAreSkippedAndValidOnesStillProcessed() {
        sendRaw("this is not json");
        sendRaw("{\"type\":\"OrderPlaced\"}");                        // missing fields
        sendRaw("{\"type\":\"OrderCancelled\",\"version\":1,\"orderId\":\"x\"}"); // wrong type
        OrderPlacedEvent valid = newEvent();
        send(valid);

        eventually().until(() -> receipt(valid.orderId()).isPresent() && messagesOnQueue() == 0);

        assertThat(outcomeCount("malformed")).isEqualTo(3);
        assertThat(outcomeCount("processed")).isEqualTo(1);
        assertThat(outcomeCount("failed")).isZero();
        assertThat(processedEventsTableSize()).isEqualTo(1);
        assertThat(consumer.isRunning()).isTrue();
    }
}
