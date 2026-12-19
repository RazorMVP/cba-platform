package com.cba.integration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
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
 * A.1: fixed deposit, recurring deposit and share accounts. Before A.1 none could be opened —
 * every submission failed on a NOT NULL column the entity never filled.
 */
@DisplayName("A.1 — fixed deposit, recurring deposit and share accounts")
class TermDepositShareAccountsIT extends AbstractIntegrationTest {

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    String tag;
    UUID customer;

    @BeforeEach
    void setUp() {
        tag = UUID.randomUUID().toString().substring(0, 3).toUpperCase();
        customer = activeCustomer();
    }

    private ResponseEntity<String> send(HttpMethod method, String path, Object body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, method, new HttpEntity<>(body, headers), String.class);
    }

    private JsonNode created(String path, Object body) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, path, body);
        assertThat(r.getStatusCode().value()).as(path + " → " + r.getBody()).isIn(200, 201);
        return json.readTree(r.getBody()).get("data");
    }

    private static Map<String, Object> body(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    private UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Adaeze', 'DEMO_ENC:Okafor', 'DEMO_ENC:a1-term@example.com',
                        'DEMO_ENC:+234 000 000 0011', DATE '1990-01-01', 'ACTIVE', 'a1-it')""",
                id, "A1-" + id.toString().substring(0, 8));
        return id;
    }

    private String fdProduct() throws Exception {
        return created("/api/v1/fixeddepositproducts", body(
                "name", "A1 FD " + tag, "shortName", "F" + tag, "currencyCode", "NGN",
                "minDepositAmount", 10000, "maxDepositAmount", 1000000,
                "nominalAnnualInterestRate", 12, "minDepositTerm", 3, "maxDepositTerm", 24)).get("id").asText();
    }

    private String rdProduct() throws Exception {
        return created("/api/v1/recurringdepositproducts", body(
                "name", "A1 RD " + tag, "shortName", "R" + tag, "currencyCode", "NGN",
                "mandatoryRecommendedDepositAmount", 5000, "minDepositAmount", 5000,
                "nominalAnnualInterestRate", 10, "minDepositTerm", 6, "maxDepositTerm", 36)).get("id").asText();
    }

    private String shareProduct() throws Exception {
        return created("/api/v1/shareproducts", body(
                "name", "A1 shares " + tag, "shortName", "S" + tag, "currencyCode", "NGN",
                "totalShares", 1000, "unitPrice", 100, "nominalShares", 1000,
                "minimumShares", 10, "maximumShares", 500)).get("id").asText();
    }

    private int rows(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM " + table + " WHERE customer_id = ?", Integer.class, customer);
    }

    @Test
    @DisplayName("before A.1: a fixed deposit can't be submitted (500) and nothing is stored")
    void fixedDepositCantBeSubmitted() throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/fixeddepositaccounts", body(
                "customerId", customer, "productId", fdProduct(), "depositAmount", 50000,
                "depositPeriod", 12, "depositPeriodType", "MONTHS"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(500);
        assertThat(rows("fixed_deposit_accounts")).isZero();
    }

    @Test
    @DisplayName("before A.1: a recurring deposit can't be submitted (500) and nothing is stored")
    void recurringDepositCantBeSubmitted() throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/recurringdepositaccounts", body(
                "customerId", customer, "productId", rdProduct(), "mandatoryRecommendedDepositAmount", 5000,
                "depositPeriod", 12, "depositPeriodType", "MONTHS"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(500);
        assertThat(rows("recurring_deposit_accounts")).isZero();
    }

    @Test
    @DisplayName("before A.1: a share account can't be applied for (500) and nothing is stored")
    void shareAccountCantBeApplied() throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/shareaccounts", body(
                "customerId", customer, "productId", shareProduct(), "requestedShares", 50));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(500);
        assertThat(rows("share_accounts")).isZero();
    }
}
