package com.madhukoppu.orderpipeline.consumer;

public interface ReceiptStore {

    /** Writes (or overwrites) the receipt at {@link Receipt#keyFor(String)}. */
    void write(Receipt receipt);
}
