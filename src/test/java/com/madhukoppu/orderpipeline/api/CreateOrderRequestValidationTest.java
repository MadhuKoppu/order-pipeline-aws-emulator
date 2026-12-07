package com.madhukoppu.orderpipeline.api;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CreateOrderRequestValidationTest {

    private static jakarta.validation.ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static CreateOrderRequest.Line line(String sku, int qty, String price) {
        return new CreateOrderRequest.Line(sku, qty, price == null ? null : new BigDecimal(price));
    }

    private static Set<String> invalidPaths(CreateOrderRequest request) {
        return validator.validate(request).stream()
                .map(ConstraintViolation::getPropertyPath)
                .map(Object::toString)
                .collect(Collectors.toSet());
    }

    @Test
    void validRequestHasNoViolations() {
        var request = new CreateOrderRequest("c-1", "USD", List.of(line("SKU-1", 2, "19.99")), null);
        assertThat(invalidPaths(request)).isEmpty();
    }

    @Test
    void rejectsBlankCustomerLowercaseCurrencyAndNoLines() {
        var request = new CreateOrderRequest(" ", "usd", List.of(), null);
        assertThat(invalidPaths(request)).containsExactlyInAnyOrder("customerId", "currency", "lines");
    }

    @Test
    void validatesEachLine() {
        var request = new CreateOrderRequest("c-1", "USD", List.of(
                line("", 1, "1.00"),        // blank sku
                line("B", 0, "1.00"),       // quantity must be positive
                line("C", 1, "0.00"),       // price below 0.01
                line("D", 1, "1.999"),      // more than 2 decimals
                line("E", 1, null)), null); // missing price

        assertThat(invalidPaths(request)).containsExactlyInAnyOrder(
                "lines[0].sku", "lines[1].quantity", "lines[2].unitPrice",
                "lines[3].unitPrice", "lines[4].unitPrice");
    }

    @Test
    void customerNoteIsOptionalButBounded() {
        var lines = List.of(line("SKU-1", 1, "1.00"));
        assertThat(invalidPaths(new CreateOrderRequest("c-1", "USD", lines, "leave at the door"))).isEmpty();
        assertThat(invalidPaths(new CreateOrderRequest("c-1", "USD", lines, "x".repeat(501))))
                .containsExactly("customerNote");
    }

    @Test
    void rejectsNullLineEntries() {
        var lines = new java.util.ArrayList<CreateOrderRequest.Line>();
        lines.add(null);
        assertThat(invalidPaths(new CreateOrderRequest("c-1", "USD", lines, null)))
                .anyMatch(p -> p.startsWith("lines["));
    }
}
