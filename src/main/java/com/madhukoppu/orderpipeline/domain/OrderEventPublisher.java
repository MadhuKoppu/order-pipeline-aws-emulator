package com.madhukoppu.orderpipeline.domain;

public interface OrderEventPublisher {

    void publish(OrderPlacedEvent event);
}
