package com.madhukoppu.orderpipeline.infra;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeDefinition;
import software.amazon.awssdk.services.dynamodb.model.BillingMode;
import software.amazon.awssdk.services.dynamodb.model.KeySchemaElement;
import software.amazon.awssdk.services.dynamodb.model.KeyType;
import software.amazon.awssdk.services.dynamodb.model.ResourceInUseException;
import software.amazon.awssdk.services.dynamodb.model.ScalarAttributeType;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * Creates the table, queue and bucket if they are missing. Local development only:
 * in a real account these belong in infrastructure as code, and the app's IAM role
 * should not be allowed to create them.
 *
 * <p>Runs in {@link #afterPropertiesSet()} (during bean creation), which is before
 * any {@link org.springframework.context.SmartLifecycle} starts, so the queue exists
 * by the time {@code OrderEventConsumer} looks up its URL.
 */
@Component
@Profile("emulator")
class EmulatorBootstrap implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(EmulatorBootstrap.class);

    private final PipelineProperties properties;
    private final DynamoDbClient dynamoDb;
    private final SqsClient sqs;
    private final S3Client s3;

    EmulatorBootstrap(PipelineProperties properties, DynamoDbClient dynamoDb, SqsClient sqs, S3Client s3) {
        this.properties = properties;
        this.dynamoDb = dynamoDb;
        this.sqs = sqs;
        this.s3 = s3;
    }

    @Override
    public void afterPropertiesSet() {
        createTable(properties.ordersTable());
        createTable(properties.processedEventsTable());
        createTable(properties.orderInsightsTable());
        // CreateQueue is idempotent when the attributes match.
        sqs.createQueue(r -> r.queueName(properties.orderEventsQueue()));
        createBucket(properties.receiptsBucket());
        log.atInfo().setMessage("Emulator resources ready")
                .addKeyValue("ordersTable", properties.ordersTable())
                .addKeyValue("processedEventsTable", properties.processedEventsTable())
                .addKeyValue("orderInsightsTable", properties.orderInsightsTable())
                .addKeyValue("queue", properties.orderEventsQueue())
                .addKeyValue("bucket", properties.receiptsBucket())
                .log();
    }

    /** All three tables use orderId as the partition key. */
    private void createTable(String name) {
        try {
            dynamoDb.createTable(r -> r.tableName(name)
                    .billingMode(BillingMode.PAY_PER_REQUEST)
                    .attributeDefinitions(AttributeDefinition.builder()
                            .attributeName("orderId").attributeType(ScalarAttributeType.S).build())
                    .keySchema(KeySchemaElement.builder()
                            .attributeName("orderId").keyType(KeyType.HASH).build()));
        } catch (ResourceInUseException alreadyExists) {
            log.atDebug().setMessage("Table already exists").addKeyValue("table", name).log();
        }
        dynamoDb.waiter().waitUntilTableExists(r -> r.tableName(name));
    }

    private void createBucket(String name) {
        try {
            s3.createBucket(r -> r.bucket(name));
        } catch (BucketAlreadyOwnedByYouException alreadyExists) {
            log.atDebug().setMessage("Bucket already exists").addKeyValue("bucket", name).log();
        }
    }
}
