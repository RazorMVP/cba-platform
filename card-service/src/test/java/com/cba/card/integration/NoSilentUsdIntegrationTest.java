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
 * issued through the BaaS API (the simulator's default "840"); any three letters passed as a rate's currency.
 * card-service doesn't know the bank's currency, so it is now required everywhere it is written
 * ({@code 400 CURRENCY_REQUIRED} / {@code INVALID_CURRENCY}) and stored alphabetic.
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
    @DisplayName("the four currency columns have no default")
    void columnDefaults() {
        for (String table : new String[] {"card_limits", "prepaid_wallets", "interchange_rates", "scheme_fees"}) {
            String def = jdbc.queryForObject(
                    "SELECT column_default FROM information_schema.columns "
                            + "WHERE table_name = ? AND column_name = 'currency_code'", String.class, table);
            assertThat(def).as(table).isNull();
        }
    }

    @Test
    @DisplayName("a scheme fee needs a currency; a numeric code is stored alphabetic")
    void feeWithoutCurrency() {
        int before = futureFees();
        ResponseEntity<String> missing = post("/api/v1/interchange/fees", fee(null));
        assertThat(missing.getStatusCode().value()).as(missing.getBody()).isEqualTo(400);
        assertThat(missing.getBody()).contains("CURRENCY_REQUIRED");
        assertThat(futureFees()).isEqualTo(before);

        ResponseEntity<String> numeric = post("/api/v1/interchange/fees", fee("566"));
        assertThat(numeric.getStatusCode().value()).as(numeric.getBody()).isEqualTo(201);
        UUID id = latestFee();
        fees.add(id);
        assertThat(jdbc.queryForObject("SELECT currency_code FROM scheme_fees WHERE id = ?", String.class, id))
                .isEqualTo("NGN");
    }

    @Test
    @DisplayName("an interchange rate needs a real ISO 4217 currency")
    void rateWithUnknownCurrency() {
        ResponseEntity<String> unknown = post("/api/v1/interchange/rates", rate("XYZ"));
        assertThat(unknown.getStatusCode().value()).as(unknown.getBody()).isEqualTo(400);
        assertThat(unknown.getBody()).contains("INVALID_CURRENCY");
        ResponseEntity<String> none = post("/api/v1/interchange/rates", rate("000"));
        assertThat(none.getBody()).as("000 is no currency").contains("INVALID_CURRENCY");
        ResponseEntity<String> missing = post("/api/v1/interchange/rates", rate(null));
        assertThat(missing.getStatusCode().value()).as(missing.getBody()).isEqualTo(400);
        assertThat(missing.getBody()).contains("CURRENCY_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM interchange_rates WHERE effective_from = DATE '2099-01-01'",
                Integer.class)).isZero();

        ResponseEntity<String> lower = post("/api/v1/interchange/rates", rate("ngn"));
        assertThat(lower.getStatusCode().value()).as(lower.getBody()).isEqualTo(201);
        UUID id = jdbc.queryForObject("SELECT id FROM interchange_rates WHERE effective_from = DATE '2099-01-01'",
                UUID.class);
        rates.add(id);
        assertThat(jdbc.queryForObject("SELECT currency_code FROM interchange_rates WHERE id = ?", String.class, id))
                .isEqualTo("NGN");
    }

    @Test
    @DisplayName("a card issued through the BaaS API needs a currency and keeps the one it is given")
    void baasCardWithoutCurrency() {
        UUID customer = UUID.randomUUID();
        customers.add(customer);
        ResponseEntity<String> missing = post("/card-api/v1/cards", """
                {"productId":"%s","customerId":"%s","virtual":true}""".formatted(DEBIT_PRODUCT, customer));
        assertThat(missing.getStatusCode().value()).as(missing.getBody()).isEqualTo(400);
        assertThat(missing.getBody()).contains("CURRENCY_REQUIRED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cards WHERE customer_id = ?", Integer.class, customer))
                .as("nothing issued").isZero();

        ResponseEntity<String> naira = post("/card-api/v1/cards", """
                {"productId":"%s","customerId":"%s","virtual":true,"currencyCode":"NGN"}"""
                .formatted(DEBIT_PRODUCT, customer));
        assertThat(naira.getStatusCode().value()).as(naira.getBody()).isEqualTo(201);
        assertThat(limitCurrency(customer)).isEqualTo("NGN");
    }

    @Test
    @DisplayName("the staff issue endpoint stores a numeric currency alphabetic and refuses an unknown one")
    void staffCardCurrency() {
        UUID customer = UUID.randomUUID();
        customers.add(customer);
        String pan = "42" + String.format("%014d",
                java.util.concurrent.ThreadLocalRandom.current().nextLong(100_000_000_000_000L));
        String body = """
                {"productId":"%s","customerId":"%s","virtual":true,"pan":"%s","expiryDate":"2912","currencyCode":"%s"}""";
        ResponseEntity<String> unknown = post("/api/v1/cards", body.formatted(DEBIT_PRODUCT, customer, pan, "001"));
        assertThat(unknown.getStatusCode().value()).as(unknown.getBody()).isEqualTo(400);
        assertThat(unknown.getBody()).contains("INVALID_CURRENCY");

        ResponseEntity<String> numeric = post("/api/v1/cards", body.formatted(DEBIT_PRODUCT, customer, pan, "566"));
        assertThat(numeric.getStatusCode().value()).as(numeric.getBody()).isEqualTo(201);
        assertThat(limitCurrency(customer)).isEqualTo("NGN");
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

    int futureFees() {
        return jdbc.queryForObject("SELECT count(*) FROM scheme_fees WHERE effective_from = DATE '2099-01-01'",
                Integer.class);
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
