package com.madhukoppu.orderpipeline.infra;

import com.madhukoppu.orderpipeline.consumer.ProcessedEventStore;
import java.time.Clock;
import java.util.Map;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.dynamodb.model.ConditionalCheckFailedException;

@Component
class DynamoProcessedEventStore implements ProcessedEventStore {

    private final DynamoDbClient dynamoDb;
    private final String table;
    private final Clock clock;

    DynamoProcessedEventStore(DynamoDbClient dynamoDb, PipelineProperties properties, Clock clock) {
        this.dynamoDb = dynamoDb;
        this.table = properties.processedEventsTable();
        this.clock = clock;
    }

    /**
     * A conditional PutItem: DynamoDB evaluates attribute_not_exists(orderId) and
     * writes atomically, so two concurrent deliveries cannot both "win".
     */
    @Override
    public boolean markProcessed(String orderId) {
        try {
            dynamoDb.putItem(r -> r.tableName(table)
                    .item(Map.of(
                            "orderId", AttributeValue.fromS(orderId),
                            "processedAt", AttributeValue.fromS(clock.instant().toString())))
                    .conditionExpression("attribute_not_exists(orderId)"));
            return true;
        } catch (ConditionalCheckFailedException alreadyProcessed) {
            return false;
        }
    }
}
