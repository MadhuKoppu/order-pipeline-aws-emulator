package com.madhukoppu.orderpipeline.consumer;

public interface ProcessedEventStore {

    /**
     * Atomically records that the order's event has been processed.
     *
     * @return true if this call recorded it, false if it was already recorded (a duplicate)
     */
    boolean markProcessed(String orderId);
}
