package com.madhukoppu.orderpipeline.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.madhukoppu.orderpipeline.consumer.ProcessedEventStore;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Test 4: a crash after the S3 write but before the processed-events record (and
 * so before DeleteMessage). The message reappears after the visibility timeout and
 * the redelivery completes the job. The receipt written before the crash is kept.
 */
class CrashRecoveryIT extends AbstractEmulatorIT {

    /** The real DynamoDB-backed store, wrapped so one call can be made to fail. */
    @MockitoSpyBean
    ProcessedEventStore processedEvents;

    @Test
    void redeliveryAfterCrashCompletesProcessingWithoutLosingTheReceipt() {
        OrderPlacedEvent event = newEvent();
        doThrow(new IllegalStateException("simulated crash after S3 write"))
                .doCallRealMethod()
                .when(processedEvents).markProcessed(event.orderId());

        send(event);

        // First delivery: receipt written, then the "crash".
        eventually().until(() -> outcomeCount("failed") == 1);
        assertThat(receipt(event.orderId()))
                .as("receipt written before the crash is not lost")
                .isPresent();

        // Redelivery after the 2s visibility timeout finishes the job and deletes the message.
        eventually().until(() -> processedRecord(event.orderId()).isPresent() && messagesOnQueue() == 0);

        verify(processedEvents, times(2)).markProcessed(event.orderId());
        assertThat(outcomeCount("processed")).isEqualTo(1);
        assertThat(outcomeCount("duplicate")).isZero();
        assertThat(receiptKeys(event.orderId())).hasSize(1);
        assertThat(receipt(event.orderId()).orElseThrow().get("total").decimalValue())
                .isEqualByComparingTo("25.00");
    }
}
