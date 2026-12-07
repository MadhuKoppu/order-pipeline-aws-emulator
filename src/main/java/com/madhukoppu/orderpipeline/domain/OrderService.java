package com.madhukoppu.orderpipeline.domain;

import java.time.Clock;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orders;
    private final OrderEventPublisher events;
    private final Clock clock;

    public OrderService(OrderRepository orders, OrderEventPublisher events, Clock clock) {
        this.orders = orders;
        this.events = events;
        this.clock = clock;
    }

    /**
     * Saves the order, then publishes OrderPlaced.
     *
     * <p>Known gap (dual write): if the publish fails after the save, the order
     * exists with no event, and the caller gets a 5xx. A transactional outbox or
     * DynamoDB Streams would close it; see README "Next steps".
     */
    public Order placeOrder(String customerId, String currency, List<OrderLine> lines, String customerNote) {
        Order order = Order.place(customerId, currency, lines, clock.instant(), customerNote);
        orders.save(order);
        events.publish(order.toPlacedEvent());
        log.atInfo().setMessage("Order placed")
                .addKeyValue("orderId", order.orderId())
                .addKeyValue("total", order.total())
                .log();
        return order;
    }

    public Order getOrder(String orderId) {
        return orders.findById(orderId).orElseThrow(() -> new OrderNotFoundException(orderId));
    }
}
