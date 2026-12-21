package com.cba.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GL posting PR 3e — recurring deposits on the deposit-account engine
 * (plan docs/plans/2026-12-21-gl-pr3e-recurring-deposits.md).
 *
 * <p>Commit A pins today: there is no RECURRING_DEPOSIT account type, so a recurring deposit can't be opened.
 */
@DisplayName("PR 3e — recurring deposits")
class RecurringDepositIT extends AbstractIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    @Test
    @DisplayName("before 3e: RECURRING_DEPOSIT is not an account type")
    void cannotOpen() throws Exception {
        UUID customer = activeCustomer();
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", body(
                "customerId", customer, "productId", UUID.fromString("10000000-0000-0000-0000-000000000001"),
                "accountType", "RECURRING_DEPOSIT"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        JsonNode error = json.readTree(r.getBody()).get("errors").get(0);
        assertThat(error.get("code").asText()).isEqualTo("INVALID_FIELD");
        assertThat(error.get("field").asText()).isEqualTo("accountType");
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Recurring', 'DEMO_ENC:Deposit', 'DEMO_ENC:rd@example.com',
                        'DEMO_ENC:+234 000 000 0005', DATE '1990-01-01', 'ACTIVE', 'pr3e-it')""",
                id, "RD-" + id.toString().substring(0, 8));
        return id;
    }

    ResponseEntity<String> send(HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    static Map<String, Object> body(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }
}
