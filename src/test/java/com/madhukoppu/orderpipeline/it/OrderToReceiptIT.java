package com.madhukoppu.orderpipeline.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/** Test 2: an order placed over HTTP ends up as a receipt in S3, with an insight behind the API. */
class OrderToReceiptIT extends AbstractEmulatorIT {

    @Test
    void placedOrderProducesReceiptInS3() {
        String orderId = http().post().uri("/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("customerId", "c-e2e", "currency", "EUR",
                        "lines", List.of(Map.of("sku", "SKU-9", "quantity", 3, "unitPrice", 2.50))))
                .retrieve().body(JsonNode.class).get("orderId").asString();

        // API -> DynamoDB + SQS -> consumer -> S3 + processed-events -> DeleteMessage
        eventually().until(() -> processedRecord(orderId).isPresent() && messagesOnQueue() == 0);

        JsonNode receipt = receipt(orderId).orElseThrow();
        assertThat(receipt.get("orderId").asString()).isEqualTo(orderId);
        assertThat(receipt.get("customerId").asString()).isEqualTo("c-e2e");
        assertThat(receipt.get("currency").asString()).isEqualTo("EUR");
        assertThat(receipt.get("total").decimalValue()).isEqualByComparingTo("7.50");
        assertThat(outcomeCount("processed")).isEqualTo(1);

        JsonNode insight = http().get().uri("/orders/{id}/insight", orderId).retrieve().body(JsonNode.class);
        assertThat(insight.get("orderId").asString()).isEqualTo(orderId);
        assertThat(insight.get("source").asString()).isEqualTo("LLM");
    }
}
