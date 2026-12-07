package com.madhukoppu.orderpipeline.infra;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class PipelinePropertiesTest {

    private static PipelineProperties with(Duration aiTimeout, int retries, int visibilitySeconds) {
        return new PipelineProperties("o", "p", "q", "b", "i",
                new PipelineProperties.Consumer(true, 5, 20, visibilitySeconds, Duration.ofSeconds(25)),
                new PipelineProperties.Aws(""),
                new PipelineProperties.Ai("mock", aiTimeout, retries, Duration.ZERO));
    }

    @Test
    void defaultsFitInsideTheVisibilityTimeout() {
        assertThatCode(() -> with(Duration.ofSeconds(5), 1, 30)).doesNotThrowAnyException();
    }

    @Test
    void rejectsAModelWaitThatOutlivesTheVisibilityTimeout() {
        // 10s x 2 attempts = 20s >= 15s: the message would reappear mid-call.
        assertThatIllegalArgumentException().isThrownBy(() -> with(Duration.ofSeconds(10), 1, 15))
                .withMessageContaining("visibility timeout");
    }
}
