package com.madhukoppu.orderpipeline.infra;

import com.madhukoppu.orderpipeline.infra.ai.LlmInsightGenerator;
import com.madhukoppu.orderpipeline.infra.ai.MockInsightGenerator;
import com.madhukoppu.orderpipeline.insight.FallbackInsightGenerator;
import com.madhukoppu.orderpipeline.insight.OrderInsightGenerator;
import com.madhukoppu.orderpipeline.insight.OrderInsightService;
import com.madhukoppu.orderpipeline.insight.OrderInsightStore;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Picks the insight generator from {@code pipeline.ai.provider} (env AI_PROVIDER).
 *
 * <p>application.yml sets {@code spring.ai.model.chat} from the same variable, so for
 * openai, anthropic or ollama Spring AI auto-configures exactly that ChatModel (and a
 * ChatClient.Builder), and for mock it configures none, so no key is needed.
 *
 * <p>Only the primary generator is a bean. The fallback is created here and handed to
 * the service directly, so there is one {@link OrderInsightGenerator} bean to replace
 * or spy on in tests.
 */
@Configuration(proxyBeanMethods = false)
class InsightConfig {

    private static final Logger log = LoggerFactory.getLogger(InsightConfig.class);

    @Bean
    OrderInsightGenerator orderInsightGenerator(PipelineProperties properties, Clock clock, JsonMapper json,
                                                MeterRegistry meters, ObjectProvider<ChatClient.Builder> chatClients) {
        PipelineProperties.Ai ai = properties.ai();
        String provider = ai.provider();
        log.atInfo().setMessage("Order insight provider selected").addKeyValue("provider", provider).log();
        return switch (provider) {
            case "mock" -> new MockInsightGenerator(clock, ai.mockLatency());
            case "openai", "anthropic", "ollama" -> new LlmInsightGenerator(
                    chatClients.getIfAvailable(() -> {
                        throw new IllegalStateException("AI_PROVIDER=" + provider
                                + " but Spring AI configured no ChatModel; check the provider's settings");
                    }),
                    provider, json, clock, meters);
            default -> throw new IllegalStateException(
                    "Unknown AI_PROVIDER '" + provider + "'; use mock, openai, anthropic or ollama");
        };
    }

    @Bean
    OrderInsightService orderInsightService(OrderInsightGenerator orderInsightGenerator, OrderInsightStore store,
                                            PipelineProperties properties, Clock clock, MeterRegistry meters) {
        return new OrderInsightService(orderInsightGenerator, new FallbackInsightGenerator(clock), store,
                properties.ai().timeout(), properties.ai().maxRetries(), meters);
    }
}
