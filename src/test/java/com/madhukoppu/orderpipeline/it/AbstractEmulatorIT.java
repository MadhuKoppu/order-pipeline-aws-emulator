package com.madhukoppu.orderpipeline.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.madhukoppu.orderpipeline.consumer.Receipt;
import com.madhukoppu.orderpipeline.domain.Order;
import com.madhukoppu.orderpipeline.domain.OrderLine;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import com.madhukoppu.orderpipeline.infra.PipelineProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.awaitility.core.ConditionFactory;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.AttributeValue;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Base for tests against the live AWS Emulator.
 *
 * <p>The emulator is shared state (one account, everything in memory), so each
 * test class gets its own table, queue and bucket names with a random suffix.
 * {@link DirtiesContext} gives every class a fresh Spring context (so a fresh
 * suffix) and closes it afterwards, which also stops that context's consumer.
 *
 * <p>Short wait and visibility timeouts keep redelivery tests fast; production
 * defaults (20s / 30s) are in application.yml.
 */
@Tag("emulator")
@ActiveProfiles("emulator")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "pipeline.consumer.wait-time-seconds=1",
        "pipeline.consumer.visibility-timeout-seconds=2",
        "pipeline.consumer.shutdown-timeout=5s",
        // Must stay below the 2s visibility timeout (1 + 1 retry attempts); see PipelineProperties.
        "pipeline.ai.timeout=500ms",
        "pipeline.ai.provider=mock"
})
@DirtiesContext
abstract class AbstractEmulatorIT {

    @DynamicPropertySource
    static void uniqueResourceNames(DynamicPropertyRegistry registry) {
        // Computed once per context; the suppliers below must not re-generate it.
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        registry.add("pipeline.orders-table", () -> "orders-it-" + suffix);
        registry.add("pipeline.processed-events-table", () -> "processed-events-it-" + suffix);
        registry.add("pipeline.order-events-queue", () -> "order-events-it-" + suffix);
        registry.add("pipeline.receipts-bucket", () -> "order-receipts-it-" + suffix);
        registry.add("pipeline.order-insights-table", () -> "order-insights-it-" + suffix);
    }

    @BeforeAll
    static void requireEmulatorEnvironment() {
        assertThat(System.getenv("AWS_ENDPOINT_URL"))
                .as("AWS_ENDPOINT_URL is not set. Run: ./scripts/start-emulator.sh && "
                        + "source ./scripts/emulator-env.sh && ./scripts/make-truststore.sh")
                .startsWith("https://127.0.0.1");
    }

    @Autowired protected PipelineProperties properties;
    @Autowired protected DynamoDbClient dynamoDb;
    @Autowired protected SqsClient sqs;
    @Autowired protected S3Client s3;
    @Autowired protected JsonMapper json;
    @Autowired protected MeterRegistry meters;

    @Value("${local.server.port}")
    protected int port;

    protected RestClient http() {
        return RestClient.builder()
                .baseUrl("http://localhost:" + port)
                // Return 4xx/5xx as responses instead of throwing.
                .defaultStatusHandler(status -> true, (request, response) -> { })
                .build();
    }

    protected static ConditionFactory eventually() {
        return Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(200));
    }

    protected static OrderPlacedEvent newEvent() {
        return Order.place("it-customer", "USD",
                List.of(new OrderLine("SKU-IT", 2, new BigDecimal("12.50"))),
                Instant.parse("2026-12-05T12:00:00Z")).toPlacedEvent();
    }

    protected String queueUrl() {
        return sqs.getQueueUrl(r -> r.queueName(properties.orderEventsQueue())).queueUrl();
    }

    protected void sendRaw(String body) {
        sqs.sendMessage(r -> r.queueUrl(queueUrl()).messageBody(body));
    }

    protected void send(OrderPlacedEvent event) {
        sendRaw(json.writeValueAsString(event));
    }

    /** Visible + in-flight messages; 0 means everything was deleted. */
    protected int messagesOnQueue() {
        Map<QueueAttributeName, String> attrs = sqs.getQueueAttributes(r -> r.queueUrl(queueUrl())
                .attributeNames(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
                        QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)).attributes();
        return attrs.values().stream().mapToInt(Integer::parseInt).sum();
    }

    protected Optional<JsonNode> receipt(String orderId) {
        try {
            byte[] bytes = s3.getObjectAsBytes(r -> r.bucket(properties.receiptsBucket())
                    .key(Receipt.keyFor(orderId))).asByteArray();
            return Optional.of(json.readTree(bytes));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    /** All objects under receipts/{orderId}; plain ListObjectsV2 (no optional-attributes header, which is 501). */
    protected List<String> receiptKeys(String orderId) {
        return s3.listObjectsV2(r -> r.bucket(properties.receiptsBucket()).prefix("receipts/" + orderId))
                .contents().stream().map(S3Object::key).toList();
    }

    protected Optional<Map<String, AttributeValue>> processedRecord(String orderId) {
        var item = dynamoDb.getItem(r -> r.tableName(properties.processedEventsTable())
                .key(Map.of("orderId", AttributeValue.fromS(orderId)))
                .consistentRead(true)).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(item);
    }

    protected int processedEventsTableSize() {
        return dynamoDb.scan(r -> r.tableName(properties.processedEventsTable()).consistentRead(true)).count();
    }

    protected Optional<Map<String, AttributeValue>> insightRecord(String orderId) {
        var item = dynamoDb.getItem(r -> r.tableName(properties.orderInsightsTable())
                .key(Map.of("orderId", AttributeValue.fromS(orderId)))
                .consistentRead(true)).item();
        return item == null || item.isEmpty() ? Optional.empty() : Optional.of(item);
    }

    protected int insightsTableSize() {
        return dynamoDb.scan(r -> r.tableName(properties.orderInsightsTable()).consistentRead(true)).count();
    }

    protected double insightCount(String outcome) {
        Counter counter = meters.find("ai.insight.calls").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }

    protected double outcomeCount(String outcome) {
        Counter counter = meters.find("order.events").tag("outcome", outcome).counter();
        return counter == null ? 0 : counter.count();
    }
}
