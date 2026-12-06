package com.madhukoppu.orderpipeline.consumer;

/** Result of handling one message. All three mean "safe to delete from the queue". */
public enum Outcome {
    /** First successful processing of this order's event. */
    PROCESSED,
    /** Already processed earlier; receipt re-written (identical), nothing else changed. */
    DUPLICATE,
    /** Not a valid OrderPlaced event; logged and dropped. */
    MALFORMED
}
