package com.madhukoppu.orderpipeline.it;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;

/** Test 1: POST then GET round-trips through DynamoDB. */
class OrderApiRoundTripIT extends AbstractEmulatorIT {

    @Test
    void postThenGetReturnsTheStoredOrder() {
        var created = http().post().uri("/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "customerId", "c-roundtrip",
                        "currency", "USD",
                        "lines", List.of(
                                Map.of("sku", "SKU-1", "quantity", 2, "unitPrice", 19.99),
                                Map.of("sku", "SKU-2", "quantity", 1, "unitPrice", 5.25))))
                .retrieve().toEntity(JsonNode.class);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String orderId = created.getBody().get("orderId").asString();
        assertThat(created.getHeaders().getLocation()).hasToString("/orders/" + orderId);

        var fetched = http().get().uri("/orders/{id}", orderId).retrieve().toEntity(JsonNode.class);

        assertThat(fetched.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode order = fetched.getBody();
        assertThat(order.get("orderId").asString()).isEqualTo(orderId);
        assertThat(order.get("customerId").asString()).isEqualTo("c-roundtrip");
        assertThat(order.get("total").decimalValue()).isEqualByComparingTo("45.23");
        assertThat(order.get("lines")).hasSize(2);
        assertThat(order.get("lines").get(0).get("sku").asString()).isEqualTo("SKU-1");
    }

    @Test
    void unknownOrderIs404() {
        var response = http().get().uri("/orders/{id}", "does-not-exist").retrieve().toEntity(JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void invalidOrderIs400WithFieldErrors() {
        var response = http().post().uri("/orders")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("customerId", "", "currency", "usd", "lines", List.of()))
                .retrieve().toEntity(JsonNode.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().get("errors").propertyNames())
                .containsExactlyInAnyOrder("customerId", "currency", "lines");
    }
}
