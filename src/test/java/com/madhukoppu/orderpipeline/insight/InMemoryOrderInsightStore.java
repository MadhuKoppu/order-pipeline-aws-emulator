package com.madhukoppu.orderpipeline.insight;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Test double with the same put-if-absent semantics as the DynamoDB conditional write. */
public class InMemoryOrderInsightStore implements OrderInsightStore {

    public final Map<String, OrderInsight> items = new ConcurrentHashMap<>();

    @Override
    public Optional<OrderInsight> find(String orderId) {
        return Optional.ofNullable(items.get(orderId));
    }

    @Override
    public boolean saveIfAbsent(OrderInsight insight) {
        return items.putIfAbsent(insight.orderId(), insight) == null;
    }
}
