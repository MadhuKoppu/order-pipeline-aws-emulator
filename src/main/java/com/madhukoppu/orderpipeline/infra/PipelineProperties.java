package com.madhukoppu.orderpipeline.infra;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
        @NotBlank String orderInsightsTable,
        @Valid @NotNull Consumer consumer,
        @Valid @NotNull Aws aws,
        @Valid @NotNull Ai ai) {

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

    /**
     * @param provider    mock (default), openai, anthropic or ollama; env AI_PROVIDER
     * @param timeout     per attempt; env AI_TIMEOUT
     * @param maxRetries  extra attempts after a timeout or error (invalid output is not retried)
     * @param mockLatency artificial delay of the mock model, to exercise the timeout path
     */
    public record Ai(
            @NotBlank @Pattern(regexp = "mock|openai|anthropic|ollama",
                    message = "must be one of mock, openai, anthropic, ollama") String provider,
            @NotNull Duration timeout,
            @Min(0) @Max(3) int maxRetries,
            @NotNull Duration mockLatency) {
    }
}
