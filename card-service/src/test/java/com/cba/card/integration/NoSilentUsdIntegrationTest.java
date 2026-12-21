package com.cba.card.integration;

import org.junit.jupiter.api.AfterEach;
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

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * C.4 — card-service: no silent USD. Before C.4 a currency left out became USD: column defaults on
 * card_limits, prepaid_wallets, interchange_rates and scheme_fees, a scheme fee without a currency, and every card
 * issued through the BaaS API (the simulator's default "840").
 */
@DisplayName("C.4 — a currency left out is never USD")
class NoSilentUsdIntegrationTest extends AbstractCardIntegrationTest {

    static final UUID DEBIT_PRODUCT = UUID.fromString("11111111-0001-0001-0001-000000000002");

    @Autowired TestRestTemplate rest;
    @Autowired JdbcTemplate jdbc;

    private final List<UUID> rates = new ArrayList<>();
    private final List<UUID> fees = new ArrayList<>();
    private final List<UUID> customers = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        rates.forEach(id -> jdbc.update("DELETE FROM interchange_rates WHERE id = ?", id));
        fees.forEach(id -> jdbc.update("DELETE FROM scheme_fees WHERE id = ?", id));
        for (UUID customer : customers) {
            jdbc.update("DELETE FROM card_limits WHERE card_id IN (SELECT id FROM cards WHERE customer_id = ?)", customer);
            jdbc.update("DELETE FROM physical_card_orders WHERE card_id IN (SELECT id FROM cards WHERE customer_id = ?)",
                    customer);
            jdbc.update("DELETE FROM cards WHERE customer_id = ?", customer);
        }
    }

    @Test
    @DisplayName("the four currency columns default to USD")
    void columnDefaults() {
        for (String table : new String[] {"card_limits", "prepaid_wallets", "interchange_rates", "scheme_fees"}) {
            String def = jdbc.queryForObject(
                    "SELECT column_default FROM information_schema.columns "
                            + "WHERE table_name = ? AND column_name = 'currency_code'", String.class, table);
            assertThat(def).as(table).contains("USD");
        }
    }

    @Test
    @DisplayName("a scheme fee without a currency is stored as USD")
    void feeWithoutCurrency() {
        ResponseEntity<String> resp = post("/api/v1/interchange/fees", fee(null));
        assertThat(resp.getStatusCode().value()).as(resp.getBody()).isEqualTo(201);
        UUID id = latestFee();
        fees.add(id);
        assertThat(jdbc.queryForObject("SELECT currency_code FROM scheme_fees WHERE id = ?", String.class, id))
                .isEqualTo("USD");
    }

    @Test
    @DisplayName("an interchange rate takes any three letters as its currency")
    void rateWithUnknownCurrency() {
        ResponseEntity<String> resp = post("/api/v1/interchange/rates", rate("XYZ"));
        assertThat(resp.getStatusCode().value()).as(resp.getBody()).isEqualTo(201);
        UUID id = jdbc.queryForObject("SELECT id FROM interchange_rates WHERE currency_code = 'XYZ'", UUID.class);
        rates.add(id);
    }

    @Test
    @DisplayName("a card issued through the BaaS API is always in the simulator's currency, 840 (USD)")
    void baasCardWithoutCurrency() {
        UUID customer = UUID.randomUUID();
        customers.add(customer);
        ResponseEntity<String> resp = post("/card-api/v1/cards", """
                {"productId":"%s","customerId":"%s","virtual":true}""".formatted(DEBIT_PRODUCT, customer));
        assertThat(resp.getStatusCode().value()).as(resp.getBody()).isEqualTo(201);
        assertThat(limitCurrency(customer)).isEqualTo("840");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    static String fee(String currency) {
        return """
                {"scheme":"VISA","feeType":"NETWORK","ratePercent":0.01,"fixedFee":0.10,
                 "effectiveFrom":"2099-01-01","active":false%s}""".formatted(field(currency));
    }

    static String rate(String currency) {
        return """
                {"scheme":"VISA","cardType":"DEBIT","transactionType":"PURCHASE","channel":"CARD_PRESENT",
                 "ratePercent":0.01,"fixedFee":0.10,"effectiveFrom":"2099-01-01","active":false%s}"""
                .formatted(field(currency));
    }

    static String field(String currency) {
        return currency == null ? "" : ",\"currencyCode\":\"" + currency + "\"";
    }

    UUID latestFee() {
        return jdbc.queryForObject(
                "SELECT id FROM scheme_fees WHERE effective_from = DATE '2099-01-01' ORDER BY created_at DESC LIMIT 1",
                UUID.class);
    }

    String limitCurrency(UUID customer) {
        return jdbc.queryForObject("SELECT l.currency_code FROM card_limits l JOIN cards c ON c.id = l.card_id "
                + "WHERE c.customer_id = ?", String.class, customer);
    }

    ResponseEntity<String> post(String path, String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(ROLES_TOKEN + ".ADMIN.TELLER");
        headers.setContentType(MediaType.APPLICATION_JSON);
        return rest.exchange(path, HttpMethod.POST, new HttpEntity<>(body, headers), String.class);
    }
}
