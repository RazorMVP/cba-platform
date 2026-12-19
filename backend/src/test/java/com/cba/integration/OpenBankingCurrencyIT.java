package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.dto.AccountHoldRequest;
import com.cba.partner.PartnerApiKeys;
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

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * C.3 over real HTTP and PostgreSQL: Open Banking answers a bank account in its own currency — the ledger and the
 * spendable balance apart (AISP), and funds confirmation from what may really be spent, in that currency only (CBPII).
 */
@DisplayName("Open Banking — balances and funds confirmation in the account's own currency (C.3)")
class OpenBankingCurrencyIT extends AbstractIntegrationTest {

    /** Demo KES checking product (V4): no minimum balance, so spendable = balance − holds exactly. */
    private static final UUID KES_CHECKING = UUID.fromString("10000000-0000-0000-0000-000000000005");

    @Autowired TestRestTemplate rest;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService accountService;
    @Autowired ObjectMapper json;

    private String key;
    private UUID accountId;

    @BeforeEach
    void kesAccountWithHold() {
        UUID org = UUID.randomUUID();
        jdbc.update("INSERT INTO partner_organizations (id, name, status, tier, environment) VALUES (?, ?, ?, ?, ?)",
                org, "C3-IT " + org, "PRODUCTION", "PRO", "PRODUCTION");
        key = "cba_c3it_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO partner_api_keys (organization_id, name, key_hash, key_prefix) VALUES (?, ?, ?, ?)",
                org, "c3-it", PartnerApiKeys.hash(key), key.substring(0, 12));

        UUID customer = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Cee', 'DEMO_ENC:Three', 'DEMO_ENC:c3@example.com',
                        DATE '1990-01-01', 'ACTIVE', 'c3-it')""",
                customer, "C3-" + customer.toString().substring(0, 8));
        accountId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'CHECKING', 'ACTIVE', 1000.0000, 'KES', DATE '2025-01-01', 'c3-it')""",
                accountId, "C3-" + accountId.toString().substring(0, 8), customer, KES_CHECKING);
        accountService.placeHold(accountId, new AccountHoldRequest(new BigDecimal("900.00"), "c3-it", null), "c3-it");
        consent = authorised(customer, "balances_read", "fundsconfirmation");
    }

    private String consent;

    private HttpHeaders headers() {
        HttpHeaders h = new HttpHeaders();
        h.set(HttpHeaders.AUTHORIZATION, "ApiKey " + key);
        h.setContentType(MediaType.APPLICATION_JSON);
        return h;
    }

    private String authorised(UUID customer, String... scopes) {
        ResponseEntity<Map> created = rest.exchange("/open-banking/v3.1/consents", HttpMethod.POST,
                new HttpEntity<>(Map.of("customerId", customer, "scopes", scopes), headers()), Map.class);
        assertThat(created.getStatusCode().value()).as(String.valueOf(created.getBody())).isEqualTo(201);
        String id = (String) created.getBody().get("consentId");
        jdbc.update("UPDATE open_banking_consents SET status = 'AUTHORISED' WHERE consent_id = ?", id);
        return id;
    }

    private ResponseEntity<String> confirm(String amount, String currency) {
        return rest.exchange("/open-banking/v3.1/cbpii/funds-confirmations", HttpMethod.POST,
                new HttpEntity<>(Map.of("consentId", consent, "accountId", accountId,
                        "amount", new BigDecimal(amount), "currency", currency), headers()), String.class);
    }

    @Test
    @DisplayName("AISP balance: InterimBooked = ledger 1000.00 KES, InterimAvailable = 100.00 KES left after the 900 hold")
    void balance_bookedAndAvailable() throws Exception {
        HttpHeaders h = headers();
        h.set("x-consent-id", consent);
        ResponseEntity<String> r = rest.exchange("/open-banking/v3.1/aisp/accounts/" + accountId + "/balances",
                HttpMethod.GET, new HttpEntity<>(h), String.class);

        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        JsonNode balances = json.readTree(r.getBody()).path("Data").path("Balance");
        assertThat(balances).hasSize(2);
        assertThat(balances.get(0).path("Type").asText()).isEqualTo("InterimBooked");
        assertThat(balances.get(0).path("Amount").path("Amount").asText()).isEqualTo("1000.00");
        assertThat(balances.get(0).path("Amount").path("Currency").asText()).isEqualTo("KES");
        assertThat(balances.get(1).path("Type").asText()).isEqualTo("InterimAvailable");
        assertThat(balances.get(1).path("Amount").path("Amount").asText()).isEqualTo("100.00");
        assertThat(balances.get(1).path("Amount").path("Currency").asText()).isEqualTo("KES");
    }

    @Test
    @DisplayName("CBPII: 150 of a 1000 balance with 900 on hold is not available (the ledger said yes); 100 is")
    void confirm_heldFundsNotAvailable() throws Exception {
        ResponseEntity<String> over = confirm("150.00", "KES");
        ResponseEntity<String> exact = confirm("100.00", "kes");

        assertThat(over.getStatusCode().value()).as(over.getBody()).isEqualTo(201);
        assertThat(json.readTree(over.getBody()).path("fundsAvailable").asBoolean()).isFalse();
        assertThat(json.readTree(exact.getBody()).path("fundsAvailable").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("CBPII: a USD question on the KES account is 400 CURRENCY_MISMATCH")
    void confirm_otherCurrency_mismatch() {
        ResponseEntity<String> r = confirm("1.00", "USD");

        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        assertThat(r.getBody()).contains("CURRENCY_MISMATCH").contains("KES");
    }
}
