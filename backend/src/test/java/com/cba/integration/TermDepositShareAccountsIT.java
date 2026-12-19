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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A.1: fixed deposit, recurring deposit and share accounts. Before A.1 none could be opened — every
 * submission failed on a NOT NULL column the entity never filled (500) — and the endpoints returned the
 * entity with its customer. Now: a number from a sequence, the product's rules (D3a), approve/reject from
 * SUBMITTED only, and the commands that would move money refused with 501 until it is built (D1a).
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

    private JsonNode data(ResponseEntity<String> r) throws Exception {
        return json.readTree(r.getBody()).get("data");
    }

    private String errorCode(ResponseEntity<String> r) throws Exception {
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    private ResponseEntity<String> command(String resource, String id, String command) {
        return send(HttpMethod.POST, "/api/v1/" + resource + "/" + id + "?command=" + command, null);
    }

    private ResponseEntity<String> submitFd(String product, Object amount, int period, String type) {
        return send(HttpMethod.POST, "/api/v1/fixeddepositaccounts", body(
                "customerId", customer, "productId", product, "depositAmount", amount,
                "depositPeriod", period, "depositPeriodType", type));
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
    @DisplayName("a fixed deposit is submitted with its own number, the product's currency and rate — no customer data")
    void fixedDepositSubmitted() throws Exception {
        String product = fdProduct();
        ResponseEntity<String> r = submitFd(product, 50000, 12, "MONTHS");
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(201);
        noCustomerData(r);
        JsonNode a = data(r);
        assertThat(a.get("accountNumber").asText()).matches("001-FD-\\d{7}");
        assertThat(a.get("status").asText()).isEqualTo("SUBMITTED");
        assertThat(a.get("currencyCode").asText()).isEqualTo("NGN");
        assertThat(a.get("customerId").asText()).isEqualTo(customer.toString());
        assertThat(a.get("productId").asText()).isEqualTo(product);
        assertThat(a.get("productName").asText()).isEqualTo("A1 FD " + tag);
        assertThat(a.get("nominalAnnualInterestRate").decimalValue()).isEqualByComparingTo("12");
        assertThat(a.get("depositPeriodType").asText()).isEqualTo("MONTHS");
        assertThat(a.get("maturityInstruction").asText()).isEqualTo("HOLD_AMOUNT_IN_SAVINGS");

        ResponseEntity<String> got = send(HttpMethod.GET, "/api/v1/fixeddepositaccounts/" + a.get("id").asText(), null);
        assertThat(got.getStatusCode().value()).isEqualTo(200);
        noCustomerData(got);
        assertThat(data(got).get("accountNumber").asText()).isEqualTo(a.get("accountNumber").asText());

        ResponseEntity<String> list = send(HttpMethod.GET, "/api/v1/fixeddepositaccounts?customerId=" + customer, null);
        assertThat(list.getStatusCode().value()).isEqualTo(200);
        noCustomerData(list);
        assertThat(data(list).get("content")).hasSize(1);

        String audit = jdbc.queryForObject("SELECT new_values::text FROM audit_log WHERE entity_type = 'FixedDepositAccount' "
                + "AND entity_id = ? AND action = 'SUBMIT'", String.class, a.get("id").asText());
        assertThat(audit).contains(a.get("accountNumber").asText()).doesNotContain("Adaeze", "a1-term@example.com");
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

    @Test
    @DisplayName("a fixed deposit outside the product's amount or term, or on an inactive product, is refused")
    void fixedDepositRules() throws Exception {
        String product = fdProduct();
        assertThat(errorCode(submitFd(product, 9999, 12, "MONTHS"))).isEqualTo("AMOUNT_OUT_OF_RANGE");
        assertThat(errorCode(submitFd(product, 1000001, 12, "MONTHS"))).isEqualTo("AMOUNT_OUT_OF_RANGE");
        assertThat(errorCode(submitFd(product, 50000, 2, "MONTHS"))).isEqualTo("TERM_OUT_OF_RANGE");
        assertThat(errorCode(submitFd(product, 50000, 25, "MONTHS"))).isEqualTo("TERM_OUT_OF_RANGE");
        assertThat(errorCode(submitFd(product, 50000, 3, "YEARS"))).isEqualTo("TERM_OUT_OF_RANGE");
        assertThat(errorCode(submitFd(product, 50000, 60, "DAYS"))).isEqualTo("TERM_OUT_OF_RANGE");
        assertThat(submitFd(product, 50000, 100, "DAYS").getStatusCode().value()).isEqualTo(201);

        ResponseEntity<String> badType = submitFd(product, 50000, 12, "FORTNIGHTS");
        assertThat(badType.getStatusCode().value()).isEqualTo(400);
        assertThat(errorCode(badType)).isEqualTo("INVALID_FIELD");

        jdbc.update("UPDATE fixed_deposit_products SET active = FALSE WHERE id = ?::uuid", product);
        assertThat(errorCode(submitFd(product, 50000, 12, "MONTHS"))).isEqualTo("PRODUCT_INACTIVE");
    }

    @Test
    @DisplayName("a customer who hasn't completed KYC can't open any of the three")
    void kycRequired() throws Exception {
        String fd = fdProduct();
        String rd = rdProduct();
        String sh = shareProduct();
        jdbc.update("UPDATE customers SET kyc_status = 'PENDING_KYC' WHERE id = ?", customer);
        assertThat(errorCode(submitFd(fd, 50000, 12, "MONTHS"))).isEqualTo("CUSTOMER_NOT_KYC_ACTIVE");
        assertThat(errorCode(send(HttpMethod.POST, "/api/v1/recurringdepositaccounts", body(
                "customerId", customer, "productId", rd, "mandatoryRecommendedDepositAmount", 5000,
                "depositPeriod", 12, "depositPeriodType", "MONTHS")))).isEqualTo("CUSTOMER_NOT_KYC_ACTIVE");
        assertThat(errorCode(send(HttpMethod.POST, "/api/v1/shareaccounts", body(
                "customerId", customer, "productId", sh, "requestedShares", 50)))).isEqualTo("CUSTOMER_NOT_KYC_ACTIVE");
        assertThat(rows("fixed_deposit_accounts") + rows("recurring_deposit_accounts") + rows("share_accounts")).isZero();
    }

    @Test
    @DisplayName("concurrent fixed deposit submissions get distinct numbers")
    void distinctNumbers() throws Exception {
        String product = fdProduct();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (int i = 0; i < 6; i++) futures.add(pool.submit(() -> submitFd(product, 50000, 12, "MONTHS")));
            Set<String> numbers = new HashSet<>();
            for (Future<ResponseEntity<String>> f : futures) {
                ResponseEntity<String> r = f.get(60, TimeUnit.SECONDS);
                assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(201);
                numbers.add(data(r).get("accountNumber").asText());
            }
            assertThat(numbers).hasSize(6);
        } finally {
            pool.shutdownNow();
        }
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

    @Test
    @DisplayName("a recurring deposit is submitted with its own number and the product's rules")
    void recurringDeposit() throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/recurringdepositaccounts", body(
                "customerId", customer, "productId", rdProduct(), "mandatoryRecommendedDepositAmount", 5000,
                "depositPeriod", 12, "depositPeriodType", "MONTHS"));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(201);
        noCustomerData(r);
        JsonNode a = data(r);
        assertThat(a.get("accountNumber").asText()).matches("001-RD-\\d{7}");
        assertThat(a.get("currencyCode").asText()).isEqualTo("NGN");
        assertThat(a.get("mandatoryRecommendedDepositAmount").decimalValue()).isEqualByComparingTo("5000");
        assertThat(a.get("nominalAnnualInterestRate").decimalValue()).isEqualByComparingTo("10");
        String id = a.get("id").asText();

        assertThat(data(command("recurringdepositaccounts", id, "approve")).get("status").asText()).isEqualTo("APPROVED");
        for (String moneyCommand : new String[] {"activate", "mature", "prematureClose"}) {
            ResponseEntity<String> m = command("recurringdepositaccounts", id, moneyCommand);
            assertThat(m.getStatusCode().value()).as(moneyCommand).isEqualTo(501);
            assertThat(errorCode(m)).isEqualTo("NOT_BUILT_YET");
        }

        assertThat(errorCode(send(HttpMethod.POST, "/api/v1/recurringdepositaccounts", body(
                "customerId", customer, "productId", rdProduct2(), "mandatoryRecommendedDepositAmount", 4999,
                "depositPeriod", 12, "depositPeriodType", "MONTHS")))).isEqualTo("AMOUNT_OUT_OF_RANGE");
    }

    private String rdProduct2() throws Exception {
        tag = UUID.randomUUID().toString().substring(0, 3).toUpperCase();
        return rdProduct();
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
