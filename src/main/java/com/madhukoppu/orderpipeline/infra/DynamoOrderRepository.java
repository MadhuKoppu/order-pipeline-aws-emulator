package com.madhukoppu.orderpipeline.infra;

import com.madhukoppu.orderpipeline.domain.Order;
import com.madhukoppu.orderpipeline.domain.OrderLine;
import com.madhukoppu.orderpipeline.domain.OrderRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;

/**
 * Orders in DynamoDB via the low-level client. The item mapping is explicit (a few
 * lines per field) rather than the Enhanced Client's annotations, which keeps the
 * stored item shape visible in one place.
 */
@Repository
class DynamoOrderRepository implements OrderRepository {

    private final DynamoDbClient dynamoDb;
    private final String table;

    DynamoOrderRepository(DynamoDbClient dynamoDb, PipelineProperties properties) {
        this.dynamoDb = dynamoDb;
        this.table = properties.ordersTable();
    }

    @Override
    public void save(Order order) {
        dynamoDb.putItem(r -> r.tableName(table).item(toItem(order)));
    }

    @Override
    public Optional<Order> findById(String orderId) {
        var response = dynamoDb.getItem(r -> r.tableName(table)
                .key(Map.of("orderId", s(orderId)))
                .consistentRead(true));
        return response.hasItem() && !response.item().isEmpty()
                ? Optional.of(fromItem(response.item()))
                : Optional.empty();
    }

    private static Map<String, AttributeValue> toItem(Order order) {
        List<AttributeValue> lines = order.lines().stream()
                .map(l -> AttributeValue.fromM(Map.of(
                        "sku", s(l.sku()),
                        "quantity", n(String.valueOf(l.quantity())),
                        "unitPrice", n(l.unitPrice().toPlainString()))))
                .toList();
        Map<String, AttributeValue> item = new HashMap<>(Map.of(
                "orderId", s(order.orderId()),
                "customerId", s(order.customerId()),
                "currency", s(order.currency()),
                "lines", AttributeValue.fromL(lines),
                "total", n(order.total().toPlainString()),
                "placedAt", s(order.placedAt().toString())));
        if (order.customerNote() != null) {
            item.put("customerNote", s(order.customerNote()));
        }
        return item;
    }

    private static Order fromItem(Map<String, AttributeValue> item) {
        List<OrderLine> lines = item.get("lines").l().stream()
                .map(AttributeValue::m)
                .map(m -> new OrderLine(
                        m.get("sku").s(),
                        Integer.parseInt(m.get("quantity").n()),
                        new BigDecimal(m.get("unitPrice").n())))
                .toList();
        return new Order(
                item.get("orderId").s(),
                item.get("customerId").s(),
                item.get("currency").s(),
                lines,
                new BigDecimal(item.get("total").n()),
                Instant.parse(item.get("placedAt").s()),
                item.containsKey("customerNote") ? item.get("customerNote").s() : null);
    }

    private static AttributeValue s(String value) {
        return AttributeValue.fromS(value);
    }

    private static AttributeValue n(String value) {
        return AttributeValue.fromN(value);
    }
}
