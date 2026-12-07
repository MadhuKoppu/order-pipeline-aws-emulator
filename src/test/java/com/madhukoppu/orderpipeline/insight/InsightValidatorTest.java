package com.madhukoppu.orderpipeline.insight;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class InsightValidatorTest {

    private static final Instant NOW = Instant.parse("2026-12-06T10:00:00Z");

    private static OrderInsight insight(RiskLevel risk, List<String> reasons, String summary) {
        return new OrderInsight("o-1", risk, reasons, summary, InsightSource.LLM, "m", NOW);
    }

    @Test
    void acceptsAWellFormedInsight() {
        assertThatCode(() -> InsightValidator.validate(
                insight(RiskLevel.MEDIUM, List.of("High value", "New customer"), "x".repeat(200)), "o-1"))
                .doesNotThrowAnyException();
    }

    static Stream<Arguments> invalid() {
        return Stream.of(
                Arguments.of("missing riskLevel", insight(null, List.of("r"), "s")),
                Arguments.of("no reasons", insight(RiskLevel.LOW, List.of(), "s")),
                Arguments.of("null reasons", insight(RiskLevel.LOW, null, "s")),
                Arguments.of("four reasons", insight(RiskLevel.LOW, List.of("a", "b", "c", "d"), "s")),
                Arguments.of("blank reason", insight(RiskLevel.LOW, List.of(" "), "s")),
                Arguments.of("long reason", insight(RiskLevel.LOW, List.of("r".repeat(121)), "s")),
                Arguments.of("missing summary", insight(RiskLevel.LOW, List.of("r"), null)),
                Arguments.of("201-char summary", insight(RiskLevel.LOW, List.of("r"), "s".repeat(201))),
                Arguments.of("link in summary", insight(RiskLevel.LOW, List.of("r"), "See https://evil.example")),
                Arguments.of("markup in reason", insight(RiskLevel.LOW, List.of("<script>x</script>"), "s")),
                Arguments.of("control character", insight(RiskLevel.LOW, List.of("r"), "line\u0000break")),
                Arguments.of("wrong order", new OrderInsight("other", RiskLevel.LOW, List.of("r"), "s",
                        InsightSource.LLM, "m", NOW)),
                Arguments.of("missing model", new OrderInsight("o-1", RiskLevel.LOW, List.of("r"), "s",
                        InsightSource.LLM, null, NOW)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("invalid")
    void rejects(String why, OrderInsight insight) {
        assertThatThrownBy(() -> InsightValidator.validate(insight, "o-1"))
                .isInstanceOf(InvalidInsightException.class);
    }

    @Test
    void rejectsNull() {
        assertThatThrownBy(() -> InsightValidator.validate(null, "o-1")).isInstanceOf(InvalidInsightException.class);
    }
}
