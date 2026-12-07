package com.madhukoppu.orderpipeline.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrderTest {

    private static final Instant NOW = Instant.parse("2026-12-05T10:00:00Z");

    @Test
    void totalIsDerivedFromLinesAndRoundedToCents() {
        Order order = Order.place("c-1", "USD", List.of(
                new OrderLine("A", 3, new BigDecimal("0.333")),
                new OrderLine("B", 2, new BigDecimal("10.00"))), NOW);

        assertThat(order.total()).isEqualByComparingTo("21.00"); // 0.999 + 20.00 = 20.999
        assertThat(order.total().scale()).isEqualTo(2);
        assertThat(order.orderId()).isNotBlank();
        assertThat(order.placedAt()).isEqualTo(NOW);
    }

    @Test
    void eachPlacedOrderGetsItsOwnId() {
        List<OrderLine> lines = List.of(new OrderLine("A", 1, BigDecimal.ONE));
        assertThat(Order.place("c", "USD", lines, NOW).orderId())
                .isNotEqualTo(Order.place("c", "USD", lines, NOW).orderId());
    }

    @Test
    void placedEventCarriesTheOrderData() {
        Order order = Order.place("c-1", "EUR", List.of(new OrderLine("A", 2, new BigDecimal("1.50"))), NOW);

        OrderPlacedEvent event = order.toPlacedEvent();

        assertThat(event.type()).isEqualTo("OrderPlaced");
        assertThat(event.version()).isEqualTo(1);
        assertThat(event.orderId()).isEqualTo(order.orderId());
        assertThat(event.total()).isEqualByComparingTo("3.00");
        assertThat(event.lines()).isEqualTo(order.lines());
        assertThat(event.customerNote()).isNull();
    }

    @Test
    void customerNoteTravelsWithTheEvent() {
        Order order = Order.place("c-1", "USD", List.of(new OrderLine("A", 1, BigDecimal.ONE)), NOW, "gift wrap");
        assertThat(order.toPlacedEvent().customerNote()).isEqualTo("gift wrap");
    }

    @Test
    void orderNeedsAtLeastOneLine() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> new Order("id", "c", "USD", List.of(), BigDecimal.ONE, NOW, null));
    }

    @Test
    void linesAreImmutable() {
        var lines = new java.util.ArrayList<>(List.of(new OrderLine("A", 1, BigDecimal.ONE)));
        Order order = Order.place("c", "USD", lines, NOW);
        lines.clear();
        assertThat(order.lines()).hasSize(1);
    }

    @Test
    void lineRejectsNonPositiveQuantityAndPrice() {
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderLine("A", 0, BigDecimal.ONE));
        assertThatIllegalArgumentException().isThrownBy(() -> new OrderLine("A", 1, BigDecimal.ZERO));
    }
}
