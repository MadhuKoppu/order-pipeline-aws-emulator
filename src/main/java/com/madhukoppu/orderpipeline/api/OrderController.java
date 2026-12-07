package com.madhukoppu.orderpipeline.api;

import com.madhukoppu.orderpipeline.domain.Order;
import com.madhukoppu.orderpipeline.domain.OrderService;
import jakarta.validation.Valid;
import java.net.URI;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/orders")
class OrderController {

    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    record CreateOrderResponse(String orderId) {
    }

    @PostMapping
    ResponseEntity<CreateOrderResponse> create(@Valid @RequestBody CreateOrderRequest request) {
        Order order = orders.placeOrder(request.customerId(), request.currency(),
                request.domainLines(), request.customerNote());
        return ResponseEntity.created(URI.create("/orders/" + order.orderId()))
                .body(new CreateOrderResponse(order.orderId()));
    }

    @GetMapping("/{orderId}")
    Order get(@PathVariable String orderId) {
        return orders.getOrder(orderId);
    }
}
