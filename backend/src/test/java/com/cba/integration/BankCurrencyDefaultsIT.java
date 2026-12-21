package com.cba.integration;


import com.cba.common.time.BankTime;
import com.cba.account.AccountService;
import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * C.1: anything created without a currency gets the bank's own currency — the global
 * configuration {@code functional-currency} (IAS 21 §8) — never a hard-coded USD. An account
 * is always in its product's currency, and the bank's currency can't be changed into an
 * invalid code or once the ledger has postings (IAS 21 §35–37).
 *
 * <p>The database is shared with every other IT, so the bank's currency is set to NGN by SQL for
 * each test and put back afterwards; NGN is not the seeded value (USD), so a USD fallback shows.
 */
@DisplayName("C.1 — the bank's currency is the default; accounts follow their product")
class BankCurrencyDefaultsIT extends AbstractIntegrationTest {

    static final UUID KES_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000004");
    static final UUID KES_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000004");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoanService loanService;
    @Autowired AccountService accountService;

    String tag;
    String savedFunctionalCurrency;
    Boolean savedFunctionalEnabled;

    @BeforeEach
    void bankCurrencyIsNaira() {
        tag = UUID.randomUUID().toString().substring(0, 4).toUpperCase();
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT string_value, is_enabled FROM global_configurations WHERE name = 'functional-currency'");
        savedFunctionalCurrency = (String) row.get("string_value");
        savedFunctionalEnabled = (Boolean) row.get("is_enabled");
        jdbc.update("UPDATE global_configurations SET string_value = 'NGN', is_enabled = TRUE "
                + "WHERE name = 'functional-currency'");
    }

    @AfterEach
    void restoreBankCurrency() {
        jdbc.update("UPDATE global_configurations SET string_value = ?, is_enabled = ? WHERE name = 'functional-currency'",
                savedFunctionalCurrency, savedFunctionalEnabled);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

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

    private String errorCode(ResponseEntity<String> r) throws Exception {
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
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
                VALUES (?, ?, 'DEMO_ENC:Bank', 'DEMO_ENC:Currency', 'DEMO_ENC:c1@example.com',
                        'DEMO_ENC:+234 000 000 0001', DATE '1990-01-01', 'ACTIVE', 'c1-it')""",
                id, "C1-" + id.toString().substring(0, 8));
        return id;
    }

    private UUID kesAccount(UUID customer) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 1000.00, 'KES', DATE '2025-01-01', 'c1-it')""",
                id, "C1-" + id.toString().substring(0, 8), customer, KES_SAVINGS_PRODUCT);
        return id;
    }

    // ── products and other new records ───────────────────────────────────────

    @Test
    @DisplayName("loan product without a currency is in the bank's currency")
    void loanProduct() throws Exception {
        JsonNode p = created("/api/v1/loan-products", body(
                "name", "C1 loan " + tag, "shortName", "L" + tag.substring(0, 3),
                "minPrincipal", 100, "maxPrincipal", 1000,
                "minInterestRate", 1, "maxInterestRate", 20, "defaultInterestRate", 10,
                "minTermMonths", 1, "maxTermMonths", 12));
        assertThat(p.get("currencyCode").asText()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("deposit product without a currency is in the bank's currency")
    void depositProduct() throws Exception {
        JsonNode p = created("/api/v1/deposit-products", body(
                "name", "C1 savings " + tag, "shortName", "D" + tag.substring(0, 3), "accountType", "SAVINGS"));
        assertThat(p.get("currencyCode").asText()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("a fixed deposit product without a currency is in the bank's currency (the old module's was a 500)")
    void fixedDepositProduct() throws Exception {
        JsonNode p = created("/api/v1/deposit-products", body(
                "name", "C1 FD " + tag, "shortName", "F" + tag.substring(0, 3), "accountType", "FIXED_DEPOSIT",
                "minDepositAmount", 100, "minDepositTerm", 3, "minDepositTermType", "MONTHS"));
        assertThat(p.get("currencyCode").asText()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("a recurring deposit product without a currency is in the bank's currency (the old module's was a 500)")
    void recurringDepositProduct() throws Exception {
        JsonNode p = created("/api/v1/deposit-products", body(
                "name", "C1 RD " + tag, "shortName", "R" + tag.substring(0, 3), "accountType", "RECURRING_DEPOSIT",
                "minDepositAmount", 100, "minDepositTerm", 3, "minDepositTermType", "MONTHS",
                "recurringFrequency", 1, "recurringFrequencyType", "MONTHS"));
        assertThat(p.get("currencyCode").asText()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("share product without a currency is in the bank's currency")
    void shareProduct() throws Exception {
        JsonNode p = created("/api/v1/shareproducts", body(
                "name", "C1 shares " + tag, "shortName", "S" + tag.substring(0, 3),
                "totalShares", 1000, "unitPrice", 10, "nominalShares", 1000));
        assertThat(p.get("currencyCode").asText()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("charge without a currency is in the bank's currency (was a 500)")
    void charge() throws Exception {
        JsonNode c = created("/api/v1/charges", body(
                "name", "C1 fee " + tag, "chargeAppliesTo", "LOAN", "chargeTimeType", "SPECIFIED_DUE_DATE",
                "chargeCalculation", "FLAT", "amount", 50, "penalty", false, "active", true));
        assertThat(c.get("currencyCode").asText()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("treasury placement and interbank position without a currency are in the bank's currency")
    void treasury() throws Exception {
        JsonNode p = created("/api/v1/treasury/placements", body(
                "reference", "C1-PL-" + tag, "counterpartyName", "C1 Bank", "placementType", "TREASURY_BILL",
                "principal", 1000, "interestRate", 10,
                "startDate", BankTime.today().toString(), "maturityDate", BankTime.today().plusDays(91).toString()));
        assertThat(p.get("currencyCode").asText()).isEqualTo("NGN");

        JsonNode i = created("/api/v1/treasury/positions", body(
                "reference", "C1-IB-" + tag, "counterpartyName", "C1 Bank", "direction", "LENDING",
                "amount", 1000, "interestRate", 10, "startDate", BankTime.today().toString()));
        assertThat(i.get("currencyCode").asText()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("teller session without a currency is in the bank's currency")
    void tellerSession() throws Exception {
        UUID teller = UUID.randomUUID();
        UUID cashier = UUID.randomUUID();
        jdbc.update("INSERT INTO tellers (id, name, branch_code, status) VALUES (?, ?, '001', 'ACTIVE')",
                teller, "C1 till " + tag);
        jdbc.update("INSERT INTO cashiers (id, teller_id, staff_id) VALUES (?, ?, ?)", cashier, teller, "c1-" + tag);

        JsonNode s = created("/api/v1/tellers/" + teller + "/cashiers/" + cashier + "/sessions",
                body("openingBalance", 500));
        assertThat(s.get("currencyCode").asText()).isEqualTo("NGN");
    }

    @Test
    @DisplayName("collateral without a currency is in its loan's currency")
    void collateral() throws Exception {
        UUID customer = activeCustomer();
        UUID loan = loanService.applyForLoan(new LoanApplicationRequest(
                customer, KES_LOAN_PRODUCT, kesAccount(customer), new BigDecimal("20000.00"), 6, "c1-it")).id();

        JsonNode c = created("/api/v1/loans/" + loan + "/collaterals",
                body("value", 50000, "description", "C1 car"));
        assertThat(c.get("currencyCode").asText()).isEqualTo("KES");
    }

    @Test
    @DisplayName("a currency that isn't ISO 4217 is refused with 400 INVALID_CURRENCY")
    void invalidCurrency() throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/deposit-products", body(
                "name", "C1 bad " + tag, "shortName", "B" + tag.substring(0, 3), "accountType", "SAVINGS",
                "currencyCode", "NGA"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        assertThat(errorCode(r)).isEqualTo("INVALID_CURRENCY");
    }

    // ── accounts follow their product ────────────────────────────────────────

    @Test
    @DisplayName("an account opened without a currency is in its product's currency, not the tenant's")
    void accountTakesProductCurrency() throws Exception {
        JsonNode a = created("/api/v1/accounts", body(
                "customerId", activeCustomer().toString(), "productId", KES_SAVINGS_PRODUCT.toString(),
                "accountType", "SAVINGS"));
        assertThat(a.get("currencyCode").asText()).isEqualTo("KES");
    }

    @Test
    @DisplayName("an account in another currency than its product's is refused with 400 CURRENCY_MISMATCH")
    void accountCurrencyMismatch() throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", body(
                "customerId", activeCustomer().toString(), "productId", KES_SAVINGS_PRODUCT.toString(),
                "accountType", "SAVINGS", "currencyCode", "USD"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        assertThat(errorCode(r)).isEqualTo("CURRENCY_MISMATCH");
    }

    // ── the bank's currency itself ───────────────────────────────────────────

    @Test
    @DisplayName("GET /configurations/functional-currency returns the bank's currency")
    void readBankCurrency() throws Exception {
        ResponseEntity<String> r = rest.getForEntity("/api/v1/configurations/functional-currency", String.class);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        assertThat(json.readTree(r.getBody()).get("data").get("currencyCode").asText()).isEqualTo("NGN");
    }

    private ResponseEntity<String> setBankCurrency(String code) {
        UUID id = jdbc.queryForObject("SELECT id FROM global_configurations WHERE name = 'functional-currency'", UUID.class);
        return send(HttpMethod.PUT, "/api/v1/configurations/" + id, body("stringValue", code, "enabled", true));
    }

    @Test
    @DisplayName("the bank's currency must be an ISO 4217 code")
    void bankCurrencyMustBeIso() throws Exception {
        ResponseEntity<String> r = setBankCurrency("NGA");
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        assertThat(errorCode(r)).isEqualTo("INVALID_CURRENCY");
    }

    @Test
    @DisplayName("the bank's currency is locked once the ledger has postings (IAS 21 §35)")
    void bankCurrencyLockedAfterPostings() throws Exception {
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 0.00, 'USD', DATE '2025-01-01', 'c1-it')""",
                account, "C1-" + account.toString().substring(0, 8), activeCustomer(), USD_SAVINGS_PRODUCT);
        accountService.deposit(account, new BigDecimal("1.00"), "C1 posting", "c1-it");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM journal_entries", Long.class)).isPositive();

        ResponseEntity<String> r = setBankCurrency("EUR");
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(409);
        assertThat(errorCode(r)).isEqualTo("FUNCTIONAL_CURRENCY_LOCKED");

        ResponseEntity<String> same = setBankCurrency("NGN");
        assertThat(same.getStatusCode().value()).as("re-saving the same value is not a change → " + same.getBody())
                .isEqualTo(200);
    }
}
