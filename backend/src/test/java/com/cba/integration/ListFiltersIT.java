package com.cba.integration;

import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The staff list endpoints really filter, over HTTP and PostgreSQL. Until cont. 96 they ignored
 * what the screens sent: {@code GET /accounts} without {@code customerId} was a 400 (the Accounts
 * list never listed anything), {@code GET /loans} ignored {@code status} and {@code customerId}
 * (a customer's Loans tab showed every customer's loans), {@code GET /customers} ignored
 * {@code kycStatus} and {@code search}. The visual suite's fixtures answer every query the same
 * way, so only a test against the real backend shows it.
 *
 * <p>The database is shared with other suites: customer-scoped results are asserted exactly,
 * global filters as "every row matches and ours is there".
 */
@DisplayName("Staff list filters — accounts, loans, customers")
class ListFiltersIT extends AbstractIntegrationTest {

    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoanService loanService;

    UUID ada, bayo;
    String adaNumber, bayoNumber;
    UUID adaSavings, adaChecking, bayoSavings;
    UUID adaLoanSubmitted, adaLoanApproved, bayoLoan;

    @BeforeEach
    void data() {
        String tag = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        adaNumber = "LFA-" + tag;
        bayoNumber = "LFB-" + tag;
        ada = customer(adaNumber, "ACTIVE");
        bayo = customer(bayoNumber, "ACTIVE"); // pending KYC below: a loan needs an active customer

        adaSavings = account(ada, "SAVINGS");
        adaChecking = account(ada, "CHECKING");
        bayoSavings = account(bayo, "SAVINGS");

        adaLoanSubmitted = loan(ada, adaSavings);
        adaLoanApproved = loan(ada, adaSavings);
        loanService.approveLoan(adaLoanApproved, "list-filters-it");
        bayoLoan = loan(bayo, bayoSavings);
        jdbc.update("UPDATE customers SET kyc_status = 'PENDING_KYC' WHERE id = ?", bayo);
    }

    private UUID customer(String externalId, String kyc) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Test', 'DEMO_ENC:Customer', 'DEMO_ENC:t@example.com',
                        'DEMO_ENC:+234 000 000 0000', DATE '1990-01-01', ?, 'list-filters-it')""",
                id, externalId, kyc);
        return id;
    }

    private UUID account(UUID customer, String type) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, ?, 'ACTIVE', 1000.00, 'USD', DATE '2025-01-01', 'list-filters-it')""",
                id, "LF-" + id.toString().substring(0, 8), customer, SAVINGS_PRODUCT, type);
        return id;
    }

    private UUID loan(UUID customer, UUID account) {
        return loanService.applyForLoan(new LoanApplicationRequest(
                customer, USD_LOAN_PRODUCT, account, new BigDecimal("500.00"), 6, "list-filters-it")).id();
    }

    private JsonNode get(String path) throws Exception {
        ResponseEntity<String> r = rest.getForEntity(path, String.class);
        assertThat(r.getStatusCode().value()).as(path + " → " + r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data").get("content");
    }

    private static List<String> values(JsonNode rows, String field) {
        List<String> out = new ArrayList<>();
        rows.forEach(n -> out.add(n.get(field).asText()));
        return out;
    }

    // ── accounts ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("GET /accounts with no filter lists accounts (was 400 MISSING_PARAM)")
    void accounts_all() throws Exception {
        JsonNode rows = get("/api/v1/accounts?size=1000");
        assertThat(values(rows, "id")).contains(adaSavings.toString(), adaChecking.toString(), bayoSavings.toString());
    }

    @Test
    @DisplayName("customerId: exactly that customer's accounts")
    void accounts_byCustomer() throws Exception {
        JsonNode rows = get("/api/v1/accounts?size=1000&customerId=" + ada);
        assertThat(values(rows, "id")).containsExactlyInAnyOrder(adaSavings.toString(), adaChecking.toString());
    }

    @Test
    @DisplayName("accountType: every row of that type; with customerId, that customer's of that type")
    void accounts_byType() throws Exception {
        JsonNode all = get("/api/v1/accounts?size=1000&accountType=CHECKING");
        assertThat(values(all, "accountType")).isNotEmpty().allMatch("CHECKING"::equals);
        assertThat(values(all, "id")).contains(adaChecking.toString()).doesNotContain(adaSavings.toString());

        JsonNode mine = get("/api/v1/accounts?size=1000&accountType=SAVINGS&customerId=" + ada);
        assertThat(values(mine, "id")).containsExactly(adaSavings.toString());
    }

    // ── loans ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("customerId: exactly that customer's loans (a customer's Loans tab showed every loan)")
    void loans_byCustomer() throws Exception {
        JsonNode rows = get("/api/v1/loans?size=1000&customerId=" + ada);
        assertThat(values(rows, "id"))
                .containsExactlyInAnyOrder(adaLoanSubmitted.toString(), adaLoanApproved.toString());
    }

    @Test
    @DisplayName("status: every row in that status; with customerId, that customer's in that status")
    void loans_byStatus() throws Exception {
        JsonNode approved = get("/api/v1/loans?size=1000&status=APPROVED");
        assertThat(values(approved, "status")).isNotEmpty().allMatch("APPROVED"::equals);
        assertThat(values(approved, "id")).contains(adaLoanApproved.toString())
                .doesNotContain(adaLoanSubmitted.toString(), bayoLoan.toString());

        JsonNode mine = get("/api/v1/loans?size=1000&status=SUBMITTED&customerId=" + ada);
        assertThat(values(mine, "id")).containsExactly(adaLoanSubmitted.toString());
    }

    @Test
    @DisplayName("an unknown status is 400 INVALID_PARAMETER naming the parameter, not a 500")
    void loans_badStatus() throws Exception {
        ResponseEntity<String> r = rest.getForEntity("/api/v1/loans?status=NOT_A_STATUS", String.class);
        assertThat(r.getStatusCode().value()).isEqualTo(400);
        JsonNode error = json.readTree(r.getBody()).get("errors").get(0);
        assertThat(error.get("code").asText()).isEqualTo("INVALID_PARAMETER");
        assertThat(error.get("field").asText()).isEqualTo("status");
        assertThat(error.get("message").asText()).contains("APPROVED").doesNotContain("NOT_A_STATUS");
    }

    // ── customers ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("kycStatus: every row in that status")
    void customers_byKyc() throws Exception {
        JsonNode pending = get("/api/v1/customers?size=1000&kycStatus=PENDING_KYC");
        assertThat(values(pending, "kycStatus")).isNotEmpty().allMatch("PENDING_KYC"::equals);
        assertThat(values(pending, "id")).contains(bayo.toString()).doesNotContain(ada.toString());
    }

    @Test
    @DisplayName("search: part of the customer number, any case; combined with kycStatus")
    void customers_search() throws Exception {
        String part = adaNumber.substring(2).toLowerCase(); // "a-xxxxxxxx", lower case
        assertThat(values(get("/api/v1/customers?size=1000&search=" + part), "id"))
                .containsExactly(ada.toString());

        String tag = adaNumber.substring(4); // shared by both customers' numbers
        assertThat(values(get("/api/v1/customers?size=1000&search=" + tag), "id"))
                .containsExactlyInAnyOrder(ada.toString(), bayo.toString());
        assertThat(values(get("/api/v1/customers?size=1000&kycStatus=ACTIVE&search=" + tag), "id"))
                .containsExactly(ada.toString());
    }

    @Test
    @DisplayName("search matches the number only: a SQL LIKE wildcard is literal")
    void customers_searchWildcard() throws Exception {
        assertThat(get("/api/v1/customers?size=1000&search=%25").size()).isZero();
    }
}
