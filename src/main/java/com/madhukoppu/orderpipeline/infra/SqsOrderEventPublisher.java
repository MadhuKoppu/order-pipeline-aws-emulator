package com.madhukoppu.orderpipeline.infra;

import com.madhukoppu.orderpipeline.domain.OrderEventPublisher;
import com.madhukoppu.orderpipeline.domain.OrderPlacedEvent;
import java.util.Map;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.MessageAttributeValue;
import tools.jackson.databind.json.JsonMapper;

@Component
class SqsOrderEventPublisher implements OrderEventPublisher {

    private final SqsClient sqs;
    private final JsonMapper json;
    private final PipelineProperties properties;
    private volatile String queueUrl;

    SqsOrderEventPublisher(SqsClient sqs, JsonMapper json, PipelineProperties properties) {
        this.sqs = sqs;
        this.json = json;
        this.properties = properties;
    }

    @Override
    public void publish(OrderPlacedEvent event) {
        sqs.sendMessage(r -> r.queueUrl(queueUrl())
                .messageBody(json.writeValueAsString(event))
                .messageAttributes(Map.of("eventType",
                        MessageAttributeValue.builder().dataType("String").stringValue(event.type()).build())));
    }

    /** Resolved lazily so the app can start before the queue lookup is possible. */
    private String queueUrl() {
        String url = queueUrl;
        if (url == null) {
            url = sqs.getQueueUrl(r -> r.queueName(properties.orderEventsQueue())).queueUrl();
            queueUrl = url;
        }
        return url;
    }
}
