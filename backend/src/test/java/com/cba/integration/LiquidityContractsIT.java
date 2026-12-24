package com.cba.integration;

import com.cba.common.time.BankTime;
import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Wave 3c PR 2a: the liquidity screen's contract. Before it the position and the cash flow forecast summed
 * {@code treasury_placements.principal_amount}, a column that doesn't exist — a 500 for every currency, so the
 * nightly snapshot and "take snapshot now" failed too; the forecast added loan repayments of every currency into
 * the one asked for, counted only PENDING instalments and counted their whole {@code total_due} (paid parts
 * included); and a deleted reserve requirement only got {@code active = false}: the list still showed it, the
 * position still measured the currency against it (BREACH / WARN), and the currency could never be given a rule
 * again ({@code RESERVE_EXISTS}). Plan {@code docs/plans/2026-12-24-restyle-wave-3c-gl-cards-reports-treasury.md}.
 */
class LiquidityContractsIT extends AbstractIntegrationTest {

    /** No seeded rule, no demo account or loan: only this test's rows move its position. */
    static final String CCY = "CHF";
    static final String BASE = "/api/v1/treasury/liquidity";
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoanService loanService;

    @AfterEach
    void restore() {
        jdbc.update("DELETE FROM liquidity_reserve_requirements WHERE currency_code IN (?, 'SEK')", CCY);
        jdbc.update("DELETE FROM liquidity_snapshots WHERE currency_code = ?", CCY);
        jdbc.update("DELETE FROM treasury_placements WHERE reference LIKE 'IT-LIQ-%'");
        SecurityContextHolder.clearContext();
    }

    // ── Position, forecast, snapshot ─────────────────────────────────────────

    @Test
    @DisplayName("an active placement counts in the position, the forecast and a snapshot")
    void placementCounts() throws Exception {
        LocalDate today = BankTime.today();
        String ref = "IT-LIQ-" + UUID.randomUUID().toString().substring(0, 8);
        String id = ok(HttpMethod.POST, "/api/v1/treasury/placements",
                placement(ref, today.minusDays(10), today.plusDays(7))).get("id").asText();
        ok(HttpMethod.POST, "/api/v1/treasury/placements/" + id + "?command=activate", null);

        JsonNode position = ok(HttpMethod.GET, BASE + "/positions/" + CCY, null);
        assertThat(position.get("placementsDeployed").decimalValue()).isEqualByComparingTo("1000");

        JsonNode forecast = ok(HttpMethod.GET, BASE + "/cashflow?currency=" + CCY + "&days=30", null);
        JsonNode maturity = null;
        for (JsonNode e : forecast) if (ref.equals(e.get("reference").asText())) maturity = e;
        assertThat(maturity).as("the placement's maturity is in the forecast").isNotNull();
        assertThat(maturity.get("type").asText()).isEqualTo("PLACEMENT_MATURITY");
        assertThat(maturity.get("amount").decimalValue()).isEqualByComparingTo("1050"); // principal + expected return
        assertThat(maturity.get("date").asText()).isEqualTo(today.plusDays(7).toString());

        ok(HttpMethod.POST, BASE + "/snapshots/take", null);
        JsonNode snapshots = ok(HttpMethod.GET, BASE + "/snapshots?currency=" + CCY, null);
        assertThat(snapshots).hasSize(1);
        assertThat(snapshots.get(0).get("placementsDeployed").decimalValue()).isEqualByComparingTo("1000");
    }

    @Test
    @DisplayName("the forecast counts a loan's unpaid instalment once, in the loan's currency only")
    void loanRepaymentsInTheirCurrency() throws Exception {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("it", null, "ROLE_ADMIN"));
        LocalDate due = BankTime.today().plusDays(5);
        BigDecimal usdBefore = loanInflow("USD", due);

        UUID loan = usdLoan();
        // Instalment 1 falls due in five days with 10.00 already paid; the others are beyond the horizon.
        jdbc.update("UPDATE loan_repayment_schedule SET due_date = ?, principal_paid = 10, total_paid = 10, "
                + "status = 'PARTIALLY_PAID' WHERE loan_id = ? AND installment_no = 1", due, loan);
        BigDecimal unpaid = jdbc.queryForObject("""
                SELECT principal_due + interest_due + fees_due - principal_paid - interest_paid
                       - interest_waived - fees_paid
                FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1""", BigDecimal.class, loan);

        assertThat(loanInflow("USD", due)).isEqualByComparingTo(usdBefore.add(unpaid));
        assertThat(loanInflow(CCY, due)).as("a USD loan is not a CHF inflow").isEqualByComparingTo(BigDecimal.ZERO);
    }

    // ── Reserve requirements ─────────────────────────────────────────────────

    @Test
    @DisplayName("a deleted reserve requirement leaves the list and no longer sets the position's requirement or alert")
    void deleteStopsCounting() throws Exception {
        String id = ok(HttpMethod.POST, BASE + "/reserves", reserve("1000.00", "Rule A")).get("id").asText();
        JsonNode before = ok(HttpMethod.GET, BASE + "/positions/" + CCY, null);
        assertThat(before.get("reserveRequirement").decimalValue()).isEqualByComparingTo("1000");
        assertThat(before.get("alertLevel").asText()).isEqualTo("BREACH");

        ok(HttpMethod.DELETE, BASE + "/reserves/" + id, null);

        assertThat(rulesFor(ok(HttpMethod.GET, BASE + "/reserves", null))).isZero();
        JsonNode after = ok(HttpMethod.GET, BASE + "/positions/" + CCY, null);
        assertThat(after.get("reserveRequirement").decimalValue()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(after.get("alertLevel").asText()).isEqualTo("OK");
    }

    @Test
    @DisplayName("after a delete the currency can be given a rule again, and the new figures count")
    void recreateAfterDelete() throws Exception {
        String first = ok(HttpMethod.POST, BASE + "/reserves", reserve("1000.00", "Rule A")).get("id").asText();
        ok(HttpMethod.DELETE, BASE + "/reserves/" + first, null);

        JsonNode again = ok(HttpMethod.POST, BASE + "/reserves", reserve("2500.00", "Rule B"));
        assertThat(again.get("active").asBoolean()).isTrue();
        assertThat(again.get("regulatoryReference").asText()).isEqualTo("Rule B");

        assertThat(rulesFor(ok(HttpMethod.GET, BASE + "/reserves", null))).isEqualTo(1);
        assertThat(ok(HttpMethod.GET, BASE + "/positions/" + CCY, null).get("reserveRequirement").decimalValue())
                .isEqualByComparingTo("2500");
        // A rule in force still refuses a second one for its currency.
        assertThat(error(HttpMethod.POST, BASE + "/reserves", reserve("10.00", "Rule C"), 409)).isEqualTo("RESERVE_EXISTS");
    }

    @Test
    @DisplayName("a deleted rule can be neither edited nor deleted again")
    void deletedIsGone() throws Exception {
        String id = ok(HttpMethod.POST, BASE + "/reserves", reserve("1000.00", "Rule A")).get("id").asText();
        ok(HttpMethod.DELETE, BASE + "/reserves/" + id, null);

        assertThat(status(HttpMethod.PUT, BASE + "/reserves/" + id, reserve("5.00", "Edit"))).isEqualTo(404);
        assertThat(status(HttpMethod.DELETE, BASE + "/reserves/" + id, null)).isEqualTo(404);
    }

    @Test
    @DisplayName("a rule moved to another currency: refused while that currency has a rule, allowed over a deleted one")
    void moveToAnotherCurrency() throws Exception {
        String sek = ok(HttpMethod.POST, BASE + "/reserves", reserve("SEK", "100.00", "Old SEK")).get("id").asText();
        ok(HttpMethod.DELETE, BASE + "/reserves/" + sek, null);
        String id = ok(HttpMethod.POST, BASE + "/reserves", reserve("1000.00", "Rule A")).get("id").asText();

        // USD has a seeded rule in force.
        assertThat(error(HttpMethod.PUT, BASE + "/reserves/" + id, reserve("USD", "1000.00", "Rule A"), 409))
                .isEqualTo("RESERVE_EXISTS");
        JsonNode moved = ok(HttpMethod.PUT, BASE + "/reserves/" + id, reserve("SEK", "1000.00", "Rule A"));
        assertThat(moved.get("currencyCode").asText()).isEqualTo("SEK");
        assertThat(ok(HttpMethod.GET, BASE + "/positions/SEK", null).get("reserveRequirement").decimalValue())
                .isEqualByComparingTo("1000");
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private static Map<String, Object> reserve(String minimum, String reference) {
        return reserve(CCY, minimum, reference);
    }

    private static Map<String, Object> reserve(String currency, String minimum, String reference) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("currencyCode", currency);
        m.put("minimumBalance", new BigDecimal(minimum));
        m.put("minimumRatioPercent", new BigDecimal("10.00"));
        m.put("alertThresholdPercent", new BigDecimal("15.00"));
        m.put("regulatoryReference", reference);
        return m;
    }

    private static Map<String, Object> placement(String ref, LocalDate start, LocalDate maturity) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("reference", ref);
        m.put("counterpartyName", "IT Counterparty");
        m.put("placementType", "FIXED_DEPOSIT");
        m.put("principal", new BigDecimal("1000.00"));
        m.put("interestRate", new BigDecimal("5.00"));
        m.put("currencyCode", CCY);
        m.put("startDate", start.toString());
        m.put("maturityDate", maturity.toString());
        m.put("expectedReturn", new BigDecimal("50.00"));
        return m;
    }

    /** The forecast's loan repayment inflow on one day, in one currency (zero when there is none). */
    private BigDecimal loanInflow(String currency, LocalDate day) throws Exception {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode e : ok(HttpMethod.GET, BASE + "/cashflow?currency=" + currency + "&days=30", null)) {
            if ("LOAN_REPAYMENT".equals(e.get("type").asText()) && day.toString().equals(e.get("date").asText())) {
                assertThat(e.get("currency").asText()).isEqualTo(currency);
                sum = sum.add(e.get("amount").decimalValue());
            }
        }
        return sum;
    }

    /** A USD loan disbursed into a new customer's USD savings account. */
    private UUID usdLoan() {
        UUID customer = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Liq', 'DEMO_ENC:Uidity', 'DEMO_ENC:liq@example.com',
                        'DEMO_ENC:+234 000 000 0003', DATE '1990-01-01', 'ACTIVE', 'liq-it')""",
                customer, "LIQ-" + customer.toString().substring(0, 8));
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 1000.00, 'USD', DATE '2025-01-01', 'liq-it')""",
                account, "LIQ-" + account.toString().substring(0, 8), customer, USD_SAVINGS_PRODUCT);
        UUID loan = loanService.applyForLoan(new LoanApplicationRequest(
                customer, USD_LOAN_PRODUCT, account, new BigDecimal("1200.00"), 12, "liq-it")).id();
        loanService.approveLoan(loan, "it");
        loanService.disburseLoan(loan);
        return loan;
    }

    private static int rulesFor(JsonNode list) {
        int n = 0;
        for (JsonNode r : list) if (CCY.equals(r.get("currencyCode").asText())) n++;
        return n;
    }

    private JsonNode ok(HttpMethod method, String path, Object body) throws Exception {
        ResponseEntity<String> r = call(method, path, body);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(method + " " + path + " → " + r.getBody()).isTrue();
        return json.readTree(r.getBody()).path("data");
    }

    private String error(HttpMethod method, String path, Object body, int status) throws Exception {
        ResponseEntity<String> r = call(method, path, body);
        assertThat(r.getStatusCode().value()).as(method + " " + path + " → " + r.getBody()).isEqualTo(status);
        return json.readTree(r.getBody()).path("errors").get(0).path("code").asText();
    }

    private int status(HttpMethod method, String path, Object body) throws Exception {
        return call(method, path, body).getStatusCode().value();
    }

    private ResponseEntity<String> call(HttpMethod method, String path, Object body) throws Exception {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String payload = body == null ? null : json.writeValueAsString(body);
        return rest.exchange(path, method, new HttpEntity<>(payload, headers), String.class);
    }
}
