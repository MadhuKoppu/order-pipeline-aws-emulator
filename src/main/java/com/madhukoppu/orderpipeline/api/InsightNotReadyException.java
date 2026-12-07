package com.madhukoppu.orderpipeline.api;

/** No insight stored yet: the consumer has not processed the order, or the order does not exist. */
class InsightNotReadyException extends RuntimeException {

    InsightNotReadyException(String orderId) {
        super("Insight for order " + orderId + " is not ready yet");
    }
}
