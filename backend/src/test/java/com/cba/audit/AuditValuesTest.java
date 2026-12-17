package com.cba.audit;

import com.cba.customer.Customer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("AuditValues — facts only, never an object")
class AuditValuesTest {

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    enum Status { ACTIVE }

    record SomeRequest(String name) { }

    @Test
    @DisplayName("scalars, enums, ids, dates and lists serialise as plain JSON, in insertion order")
    void serialises() throws Exception {
        UUID id = UUID.fromString("00000000-0000-0000-0000-000000000001");
        AuditValues v = AuditValues.builder()
                .put("status", Status.ACTIVE)
                .put("id", id)
                .put("amount", new BigDecimal("120.50"))
                .put("count", 3)
                .put("active", true)
                .put("date", LocalDate.of(2026, 12, 17))
                .put("at", Instant.parse("2026-12-17T09:00:00Z"))
                .put("time", LocalTime.of(8, 30))
                .put("scopes", List.of("accounts_read", Status.ACTIVE))
                .put("nested", AuditValues.of("k", "v"))
                .put("none", null)
                .build();
        assertThat(json.writeValueAsString(v)).isEqualTo("{\"status\":\"ACTIVE\","
                + "\"id\":\"00000000-0000-0000-0000-000000000001\",\"amount\":120.50,\"count\":3,\"active\":true,"
                + "\"date\":\"2026-12-17\",\"at\":\"2026-12-17T09:00:00Z\",\"time\":\"08:30\","
                + "\"scopes\":[\"accounts_read\",\"ACTIVE\"],\"nested\":{\"k\":\"v\"},\"none\":null}");
    }

    @Test
    @DisplayName("the same JSON as the Map it replaced — stored audit rows keep their shape")
    void sameAsMap() throws Exception {
        Map<String, Object> before = new LinkedHashMap<>();
        before.put("status", "REVOKED");
        before.put("reason", "asked");
        assertThat(json.writeValueAsString(AuditValues.of("status", "REVOKED", "reason", "asked")))
                .isEqualTo(json.writeValueAsString(before));
        assertThat(json.writeValueAsString(AuditValues.text("PENDING"))).isEqualTo("\"PENDING\"");
        assertThat(AuditValues.text(null)).isNull();
    }

    @Test
    @DisplayName("an entity, a DTO, a map or any other object is refused, naming the field")
    void refusesObjects() {
        assertThatThrownBy(() -> AuditValues.of("customer", new Customer()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("'customer'").hasMessageContaining(Customer.class.getName());
        assertThatThrownBy(() -> AuditValues.of("request", new SomeRequest("Ada")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'request'");
        assertThatThrownBy(() -> AuditValues.of("items", List.of("ok", new Object())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'items[1]'");
        assertThatThrownBy(() -> AuditValues.of("map", Map.of("k", "v")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("'map'");
    }

    @Test
    @DisplayName("pairs must be complete, keys strings, and a field given once")
    void wellFormed() {
        assertThatThrownBy(() -> AuditValues.of("a")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AuditValues.of(1, "a")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AuditValues.builder().put("a", 1).put("a", 2))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("changedFields: names of the fields that differ, never their values")
    void changedFields() {
        assertThat(AuditValues.changedFields("name", "Ada", "Ada", "accountNumber", "0123", "0456"))
                .containsExactly("accountNumber");
        assertThat(AuditValues.changedFields("name", null, "Ada", "city", null, null)).containsExactly("name");
        assertThatThrownBy(() -> AuditValues.changedFields("name", null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
