package com.madhukoppu.orderpipeline.infra;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Resource names and consumer tuning, bound from {@code pipeline.*} in application.yml.
 * Integration tests override the names with a random suffix per test class.
 */
@Validated
@ConfigurationProperties("pipeline")
public record PipelineProperties(
        @NotBlank String ordersTable,
        @NotBlank String processedEventsTable,
        @NotBlank String orderEventsQueue,
        @NotBlank String receiptsBucket,
        @Valid @NotNull Consumer consumer,
        @Valid @NotNull Aws aws) {

    public record Consumer(
            boolean enabled,
            /* SQS allows 1-10 messages per ReceiveMessage call. */
            @Min(1) @Max(10) int maxMessages,
            /* 20 seconds is the SQS maximum and the cheapest form of polling. */
            @Min(0) @Max(20) int waitTimeSeconds,
            @Min(0) @Max(43_200) int visibilityTimeoutSeconds,
            @NotNull Duration shutdownTimeout) {
    }

    /**
     * @param sslBundle name of a Spring SSL bundle whose trust material the AWS HTTP
     *                  client should use. Set only by the {@code emulator} profile;
     *                  empty means the JVM's default trust store (production).
     */
    public record Aws(String sslBundle) {
    }
}
