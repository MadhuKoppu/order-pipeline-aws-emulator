package com.madhukoppu.orderpipeline.insight;

/** Model output that cannot be used: wrong shape, out-of-range values, or unsafe content. */
public class InvalidInsightException extends RuntimeException {

    public InvalidInsightException(String message) {
        super(message);
    }

    public InvalidInsightException(String message, Throwable cause) {
        super(message, cause);
    }
}
