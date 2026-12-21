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
 * A.1: fixed deposit, recurring deposit and share accounts. Before A.1 none could be opened — every
 * submission failed on a NOT NULL column the entity never filled (500) — and the endpoints returned the
 * entity with its customer. Now: a number from a sequence, the product's rules (D3a), approve/reject from
 * SUBMITTED only, and the commands that would move money refused with 501 until it is built (D1a).
 * A.2 (decision D3a): term deposits run on the deposit-account engine, so this module takes no new fixed or
 * recurring deposit applications (410); those already submitted are still read and decided.
 */
@DisplayName("A.1 / A.2 — fixed deposit, recurring deposit and share accounts")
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

    private JsonNode data(ResponseEntity<String> r) throws Exception {
        return json.readTree(r.getBody()).get("data");
    }

    private String errorCode(ResponseEntity<String> r) throws Exception {
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    private ResponseEntity<String> command(String resource, String id, String command) {
        return send(HttpMethod.POST, "/api/v1/" + resource + "/" + id + "?command=" + command, null);
    }

    /**
     * A fixed deposit application as A.1 stored it, built by SQL — the lifecycle commands (approve, reject, 501)
     * must keep working for any application already submitted, whatever happens to new submissions (A.2).
     */
    private String fdApplication(String product) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO fixed_deposit_accounts (id, account_number, customer_id, product_id, currency_code,
                    deposit_amount, deposit_period, deposit_period_type, nominated_annual_interest_rate, submitted_on_date)
                VALUES (?, ?, ?, ?::uuid, 'NGN', 50000, 12, 'MONTHS', 12, CURRENT_DATE)""",
                id, "001-FD-T" + id.toString().substring(0, 8), customer, product);
        return id.toString();
    }

    /** A recurring deposit application as A.1 stored it, built by SQL (see {@link #fdApplication}). */
    private String rdApplication(String product) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO recurring_deposit_accounts (id, account_number, customer_id, product_id, currency_code,
                    recurring_deposit_amount, deposit_period, deposit_period_type, nominated_annual_interest_rate,
                    submitted_on_date)
                VALUES (?, ?, ?, ?::uuid, 'NGN', 5000, 12, 'MONTHS', 10, CURRENT_DATE)""",
                id, "001-RD-T" + id.toString().substring(0, 8), customer, product);
        return id.toString();
    }

    /** The customer's personal data must never be in a response (the entity, with its customer, was returned). */
    private static void noCustomerData(ResponseEntity<String> r) {
        assertThat(r.getBody()).doesNotContain("Adaeze", "Okafor", "a1-term@example.com", "+234 000 000 0011",
                "firstName", "email", "nationalId");
    }

    // ── fixed deposits ───────────────────────────────────────────────────────

    @Test
    @DisplayName("A.2: new fixed and recurring deposit applications answer 410 — term deposits are deposit accounts")
    void newApplicationsGone() throws Exception {
        String fd = fdProduct();
        String rd = rdProduct();
        for (Object payload : new Object[] {
                body("customerId", customer, "productId", fd, "depositAmount", 50000,
                        "depositPeriod", 12, "depositPeriodType", "MONTHS"),
                body("depositPeriodType", "FORTNIGHTS"),   // whatever the body, nothing is read or validated
                null}) {
            ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/fixeddepositaccounts", payload);
            assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(410);
            assertThat(errorCode(r)).isEqualTo("OPEN_AS_FIXED_DEPOSIT_ACCOUNT");
            assertThat(r.getBody()).contains("POST /api/v1/accounts").contains("FIXED_DEPOSIT");
        }
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/recurringdepositaccounts", body(
                "customerId", customer, "productId", rd, "mandatoryRecommendedDepositAmount", 5000,
                "depositPeriod", 12, "depositPeriodType", "MONTHS"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(410);
        assertThat(errorCode(r)).isEqualTo("RECURRING_DEPOSIT_NOT_AVAILABLE");
        assertThat(rows("fixed_deposit_accounts") + rows("recurring_deposit_accounts")).isZero();
    }

    @Test
    @DisplayName("a customer who hasn't completed KYC can't apply for shares")
    void kycRequired() throws Exception {
        String sh = shareProduct();
        jdbc.update("UPDATE customers SET kyc_status = 'PENDING_KYC' WHERE id = ?", customer);
        assertThat(errorCode(send(HttpMethod.POST, "/api/v1/shareaccounts", body(
                "customerId", customer, "productId", sh, "requestedShares", 50)))).isEqualTo("CUSTOMER_NOT_KYC_ACTIVE");
        assertThat(rows("share_accounts")).isZero();
    }

    @Test
    @DisplayName("a fixed deposit is approved once; activate, mature and prematureClose move money and answer 501")
    void fixedDepositLifecycle() throws Exception {
        String id = fdApplication(fdProduct());

        ResponseEntity<String> got = send(HttpMethod.GET, "/api/v1/fixeddepositaccounts/" + id, null);
        assertThat(got.getStatusCode().value()).isEqualTo(200);
        noCustomerData(got);
        assertThat(data(got).get("status").asText()).isEqualTo("SUBMITTED");

        ResponseEntity<String> approved = command("fixeddepositaccounts", id, "approve");
        assertThat(approved.getStatusCode().value()).as(approved.getBody()).isEqualTo(200);
        assertThat(data(approved).get("status").asText()).isEqualTo("APPROVED");
        assertThat(data(approved).get("approvedOnDate").isNull()).isFalse();

        ResponseEntity<String> again = command("fixeddepositaccounts", id, "approve");
        assertThat(again.getStatusCode().value()).isEqualTo(409);
        assertThat(errorCode(again)).isEqualTo("INVALID_ACCOUNT_STATE");

        for (String moneyCommand : new String[] {"activate", "mature", "prematureClose"}) {
            ResponseEntity<String> r = command("fixeddepositaccounts", id, moneyCommand);
            assertThat(r.getStatusCode().value()).as(moneyCommand + " → " + r.getBody()).isEqualTo(501);
            assertThat(errorCode(r)).isEqualTo("NOT_BUILT_YET");
        }
        assertThat(jdbc.queryForObject("SELECT status FROM fixed_deposit_accounts WHERE id = ?::uuid", String.class, id))
                .isEqualTo("APPROVED");

        ResponseEntity<String> unknown = command("fixeddepositaccounts", id, "explode");
        assertThat(unknown.getStatusCode().value()).isEqualTo(400);
        assertThat(errorCode(unknown)).isEqualTo("UNKNOWN_COMMAND");
    }

    @Test
    @DisplayName("a rejected fixed deposit can't be approved")
    void fixedDepositRejected() throws Exception {
        String id = fdApplication(fdProduct());
        ResponseEntity<String> rejected = command("fixeddepositaccounts", id, "reject");
        assertThat(data(rejected).get("status").asText()).isEqualTo("REJECTED");
        assertThat(data(rejected).get("rejectedOnDate").isNull()).isFalse();
        ResponseEntity<String> approve = command("fixeddepositaccounts", id, "approve");
        assertThat(approve.getStatusCode().value()).isEqualTo(409);
        assertThat(errorCode(approve)).isEqualTo("INVALID_ACCOUNT_STATE");
    }

    // ── recurring deposits ───────────────────────────────────────────────────

    @Test
    @DisplayName("a recurring deposit application is approved; its money commands answer 501")
    void recurringDepositLifecycle() throws Exception {
        String id = rdApplication(rdProduct());
        ResponseEntity<String> got = send(HttpMethod.GET, "/api/v1/recurringdepositaccounts/" + id, null);
        assertThat(got.getStatusCode().value()).isEqualTo(200);
        noCustomerData(got);
        assertThat(data(got).get("mandatoryRecommendedDepositAmount").decimalValue()).isEqualByComparingTo("5000");

        assertThat(data(command("recurringdepositaccounts", id, "approve")).get("status").asText()).isEqualTo("APPROVED");
        ResponseEntity<String> again = command("recurringdepositaccounts", id, "approve");
        assertThat(again.getStatusCode().value()).isEqualTo(409);
        for (String moneyCommand : new String[] {"activate", "mature", "prematureClose"}) {
            ResponseEntity<String> m = command("recurringdepositaccounts", id, moneyCommand);
            assertThat(m.getStatusCode().value()).as(moneyCommand).isEqualTo(501);
            assertThat(errorCode(m)).isEqualTo("NOT_BUILT_YET");
        }
    }

    // ── share accounts ───────────────────────────────────────────────────────

    @Test
    @DisplayName("a share account is applied for and approved; activate, close, purchase and redeem answer 501")
    void shareAccount() throws Exception {
        String product = shareProduct();
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/shareaccounts", body(
                "customerId", customer, "productId", product, "requestedShares", 50));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(201);
        noCustomerData(r);
        JsonNode a = data(r);
        assertThat(a.get("accountNumber").asText()).matches("001-SH-\\d{7}");
        assertThat(a.get("currencyCode").asText()).isEqualTo("NGN");
        assertThat(a.get("approvedShares").asLong()).isZero();
        assertThat(a.get("unitPrice").decimalValue()).isEqualByComparingTo("100");
        String id = a.get("id").asText();

        ResponseEntity<String> approved = command("shareaccounts", id, "approve");
        assertThat(data(approved).get("status").asText()).isEqualTo("APPROVED");
        assertThat(data(approved).get("approvedShares").asLong()).isEqualTo(50);

        for (String moneyCommand : new String[] {"activate", "close"}) {
            ResponseEntity<String> m = command("shareaccounts", id, moneyCommand);
            assertThat(m.getStatusCode().value()).as(moneyCommand).isEqualTo(501);
            assertThat(errorCode(m)).isEqualTo("NOT_BUILT_YET");
        }
        for (String type : new String[] {"purchase", "redeem"}) {
            ResponseEntity<String> m = send(HttpMethod.POST, "/api/v1/shareaccounts/" + id + "/transactions?type=" + type,
                    body("numberOfShares", 5));
            assertThat(m.getStatusCode().value()).as(type).isEqualTo(501);
            assertThat(errorCode(m)).isEqualTo("NOT_BUILT_YET");
        }
        ResponseEntity<String> txns = send(HttpMethod.GET, "/api/v1/shareaccounts/" + id + "/transactions", null);
        assertThat(txns.getStatusCode().value()).isEqualTo(200);
        assertThat(data(txns).get("content")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT shares_issued FROM share_products WHERE id = ?::uuid", Long.class, product))
                .isZero();
    }

    @Test
    @DisplayName("shares outside the product's minimum and maximum are refused")
    void shareRules() throws Exception {
        String product = shareProduct();
        for (long shares : new long[] {9, 501, 0}) {
            ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/shareaccounts", body(
                    "customerId", customer, "productId", product, "requestedShares", shares));
            assertThat(errorCode(r)).as("shares " + shares).isEqualTo("SHARES_OUT_OF_RANGE");
        }
        assertThat(rows("share_accounts")).isZero();
    }
}
