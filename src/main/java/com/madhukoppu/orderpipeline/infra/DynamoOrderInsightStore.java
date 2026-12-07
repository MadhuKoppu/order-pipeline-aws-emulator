package com.madhukoppu.orderpipeline.infra;

import com.madhukoppu.orderpipeline.insight.InsightSource;
import com.madhukoppu.orderpipeline.insight.OrderInsight;
import com.madhukoppu.orderpipeline.insight.OrderInsightStore;
import com.madhukoppu.orderpipeline.insight.RiskLevel;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

/** The order-insights table: one item per orderId, written once with attribute_not_exists. */
@Component
class DynamoOrderInsightStore implements OrderInsightStore {

    private final DynamoDbClient dynamoDb;
    private final String table;

    DynamoOrderInsightStore(DynamoDbClient dynamoDb, PipelineProperties properties) {
        this.dynamoDb = dynamoDb;
        this.table = properties.orderInsightsTable();
    }

    @Override
    public Optional<OrderInsight> find(String orderId) {
        var response = dynamoDb.getItem(r -> r.tableName(table)
                .key(Map.of("orderId", AttributeValue.fromS(orderId)))
                .consistentRead(true));
        return response.hasItem() && !response.item().isEmpty()
                ? Optional.of(fromItem(response.item()))
                : Optional.empty();
    }

    @Override
    public boolean saveIfAbsent(OrderInsight insight) {
        try {
            dynamoDb.putItem(r -> r.tableName(table)
                    .item(toItem(insight))
                    .conditionExpression("attribute_not_exists(orderId)"));
            return true;
        } catch (ConditionalCheckFailedException alreadyStored) {
            return false;
        }
    }

    private static Map<String, AttributeValue> toItem(OrderInsight insight) {
        return Map.of(
                "orderId", AttributeValue.fromS(insight.orderId()),
                "riskLevel", AttributeValue.fromS(insight.riskLevel().name()),
                // A list (L), not a string set (SS): order matters and duplicates are allowed.
                "reasons", AttributeValue.fromL(insight.reasons().stream().map(AttributeValue::fromS).toList()),
                "summary", AttributeValue.fromS(insight.summary()),
                "source", AttributeValue.fromS(insight.source().name()),
                "model", AttributeValue.fromS(insight.model()),
                "createdAt", AttributeValue.fromS(insight.createdAt().toString()));
    }

    private static OrderInsight fromItem(Map<String, AttributeValue> item) {
        return new OrderInsight(
                item.get("orderId").s(),
                RiskLevel.valueOf(item.get("riskLevel").s()),
                item.get("reasons").l().stream().map(AttributeValue::s).toList(),
                item.get("summary").s(),
                InsightSource.valueOf(item.get("source").s()),
                item.get("model").s(),
                Instant.parse(item.get("createdAt").s()));
    }
}
