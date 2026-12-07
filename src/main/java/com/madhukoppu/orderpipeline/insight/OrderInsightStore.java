package com.madhukoppu.orderpipeline.insight;

import java.util.Optional;

/** Port: durable storage of the first insight generated for each order. */
public interface OrderInsightStore {

    Optional<OrderInsight> find(String orderId);

    /**
     * Stores the insight unless one already exists for the order (a conditional write).
     *
     * @return true if this call stored it, false if another delivery got there first
     */
    boolean saveIfAbsent(OrderInsight insight);
}
