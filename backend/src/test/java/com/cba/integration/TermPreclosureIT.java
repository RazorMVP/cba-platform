package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.AccountHoldRequest;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.common.exception.CbaException;
import com.cba.common.time.BankTime;
import com.cba.product.LockInFrequencyType;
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
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GL posting PR 3c (plan {@code docs/plans/2026-12-21-gl-pr3-term-deposits.md}, D3a): closing a term deposit before
 * maturity, over HTTP and PostgreSQL. The bank's day is pinned to 2026-12-21; each deposit is 5,000 USD at the demo
 * product's 5 % with a 2-point pre-closure reduction, started 2026-06-21 (183 days held):
 * at 5 % 125.3425 accrued, at the penal 3 % 75.2055 paid, 50.1370 reversed, 7.52 withholding tax.
 */
@DisplayName("PR 3c — term deposit pre-closure")
class TermPreclosureIT extends AbstractIntegrationTest {

    static final UUID USD_FD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000003");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
    static final LocalDate START = LocalDate.of(2026, 6, 21);

    @Autowired AccountService accountService;
    @Autowired TermDepositService termDepositService;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;

    @BeforeEach
    void pinTheBankDay() {
        BankTime.useClock(Clock.fixed(Instant.parse("2026-12-21T11:00:00Z"), LAGOS));
    }

    @AfterEach
    void releaseTheClock() {
        BankTime.useSystemClock(LAGOS);
    }

    @Test
    @DisplayName("the quote equals the payout: penal-rate interest paid, the over-accrual reversed to 5002, principal intact")
    void quoteEqualsPayout() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START);

        JsonNode quote = data(send(HttpMethod.GET, "/api/v1/accounts/" + fd + "/term/preclosure-quote", null));
        assertThat(quote.get("daysHeld").asLong()).isEqualTo(183);
        assertThat(quote.get("penalRate").decimalValue()).isEqualByComparingTo("3");
        assertThat(quote.get("interestAtBookedRate").decimalValue()).isEqualByComparingTo("125.3425");
        assertThat(quote.get("interestPaid").decimalValue()).isEqualByComparingTo("75.2055");
        assertThat(quote.get("reversal").decimalValue()).isEqualByComparingTo("50.1370");
        assertThat(quote.get("withholdingTax").decimalValue()).isEqualByComparingTo("7.52");
        assertThat(quote.get("payout").decimalValue()).isEqualByComparingTo("5067.6855");

        ResponseEntity<String> closed = send(HttpMethod.POST, "/api/v1/accounts/" + fd + "?command=prematureClose",
                body("reason", "customer needs the money"));
        assertThat(closed.getStatusCode().value()).isEqualTo(200);
        JsonNode term = json.readTree(closed.getBody()).get("data").get("term");
        assertThat(term.get("status").asText()).isEqualTo("PRE_CLOSED");
        assertThat(term.get("closedOn").asText()).isEqualTo(TODAY.toString());
        assertThat(term.get("paidRate").decimalValue()).isEqualByComparingTo("3");

        assertThat(balance(fd)).as("exactly what was quoted").isEqualByComparingTo(quote.get("payout").decimalValue());
        assertThat(balance(fd)).as("the principal is never touched").isGreaterThanOrEqualTo(new BigDecimal("5000"));
        assertThat(glNet(fd, "2003")).as("accrued, partly reversed, the rest paid").isEqualByComparingTo("0");
        assertThat(glNet(fd, "5002")).as("the expense is what the customer got").isEqualByComparingTo("75.2055");
        assertThat(glNet(fd, "2600")).isEqualByComparingTo("-7.52");
        assertThat(glNet(fd, "2002")).isEqualByComparingTo("-5067.6855");
        assertThat(unbalancedJournals(fd)).isZero();
        assertThat(status(fd)).as("no target: the money stays, unlocked").isEqualTo("ACTIVE");
        accountService.withdraw(fd, new BigDecimal("1.00"), "after pre-closure", "it");

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM decision_reasons WHERE entity_id = ? AND action = 'TERM_PRECLOSED'""",
                Integer.class, fd.toString())).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT new_values::text FROM audit_log WHERE entity_id = ? AND action = 'TERM_PRECLOSED'""",
                String.class, fd.toString())).contains("reasonId").doesNotContain("customer needs the money");
    }

    @Test
    @DisplayName("with a target the whole payout moves there and the deposit closes")
    void payoutToTarget() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START);

        ResponseEntity<String> closed = send(HttpMethod.POST, "/api/v1/accounts/" + fd + "?command=prematureClose",
                body("reason", "moving to savings", "targetAccountId", savings));
        assertThat(closed.getStatusCode().value()).isEqualTo(200);
        assertThat(status(fd)).isEqualTo("CLOSED");
        assertThat(balance(fd)).isEqualByComparingTo("0");
        assertThat(balance(savings)).isEqualByComparingTo("10067.6855");
        assertThat(glNet(fd, "2002")).isEqualByComparingTo("0");
        assertThat(unbalancedJournals(fd)).isZero();
    }

    @Test
    @DisplayName("a reduction larger than the booked rate pays no interest, never less than the principal")
    void penalRateFlooredAtZero() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START);
        BigDecimal reduction = jdbc.queryForObject(
                "SELECT pre_closure_rate_reduction FROM deposit_products WHERE id = ?", BigDecimal.class, USD_FD_PRODUCT);
        jdbc.update("UPDATE deposit_products SET pre_closure_rate_reduction = 10 WHERE id = ?", USD_FD_PRODUCT);
        try {
            assertThat(send(HttpMethod.POST, "/api/v1/accounts/" + fd + "?command=prematureClose",
                    body("reason", "all interest forfeited")).getStatusCode().value()).isEqualTo(200);
        } finally {
            jdbc.update("UPDATE deposit_products SET pre_closure_rate_reduction = ? WHERE id = ?", reduction, USD_FD_PRODUCT);
        }
        assertThat(balance(fd)).isEqualByComparingTo("5000");
        assertThat(glNet(fd, "5002")).as("every accrued day reversed").isEqualByComparingTo("0");
        assertThat(glNet(fd, "2003")).isEqualByComparingTo("0");
        assertThat(glNet(fd, "2600")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("refused without a reason, with a lien, when frozen, in lock-in, on the maturity date, to another customer")
    void refusals() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "20000.00");
        UUID fd = runningDeposit(customer, savings, START);
        String close = "/api/v1/accounts/" + fd + "?command=prematureClose";

        assertThat(errorCode(send(HttpMethod.POST, close, body("reason", " ")))).isEqualTo("REASON_REQUIRED");
        UUID stranger = savings(activeCustomer(), "1.00");
        assertThat(errorCode(send(HttpMethod.POST, close, body("reason", "x", "targetAccountId", stranger))))
                .isEqualTo("INVALID_MATURITY_TARGET");

        UUID hold = accountService.placeHold(fd, new AccountHoldRequest(new BigDecimal("100"), "loan lien", null), "it").id();
        assertThat(errorCode(send(HttpMethod.POST, close, body("reason", "x")))).isEqualTo("ACCOUNT_HAS_ACTIVE_HOLDS");
        accountService.releaseHold(fd, hold, "it");

        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", fd);
        assertThat(errorCode(send(HttpMethod.POST, close, body("reason", "x")))).isEqualTo("ACCOUNT_NOT_ACTIVE");
        jdbc.update("UPDATE accounts SET status = 'ACTIVE' WHERE id = ?", fd);

        Map<String, Object> lockin = jdbc.queryForMap("""
                SELECT p.lockin_period_frequency AS n, p.lockin_period_frequency_type AS t, c.is_enabled AS e
                FROM deposit_products p, global_configurations c
                WHERE p.id = ? AND c.name = 'enforce-lockin-period-withdrawal'""", USD_FD_PRODUCT);
        jdbc.update("UPDATE deposit_products SET lockin_period_frequency = 12, lockin_period_frequency_type = 'MONTHS' WHERE id = ?",
                USD_FD_PRODUCT);
        jdbc.update("UPDATE global_configurations SET is_enabled = TRUE WHERE name = 'enforce-lockin-period-withdrawal'");
        try {
            assertThat(errorCode(send(HttpMethod.POST, close, body("reason", "x")))).isEqualTo("ACCOUNT_IN_LOCKIN_PERIOD");
        } finally {
            jdbc.update("UPDATE deposit_products SET lockin_period_frequency = ?, lockin_period_frequency_type = ? WHERE id = ?",
                    lockin.get("n"), lockin.get("t"), USD_FD_PRODUCT);
            jdbc.update("UPDATE global_configurations SET is_enabled = ? WHERE name = 'enforce-lockin-period-withdrawal'",
                    lockin.get("e"));
        }

        jdbc.update("UPDATE deposit_account_terms SET maturity_date = ? WHERE account_id = ?", TODAY, fd);
        ResponseEntity<String> matured = send(HttpMethod.POST, close, body("reason", "x"));
        assertThat(matured.getStatusCode().value()).isEqualTo(409);
        assertThat(errorCode(matured)).isEqualTo("TERM_MATURED");
        assertThat(errorCode(send(HttpMethod.GET, "/api/v1/accounts/" + fd + "/term/preclosure-quote", null)))
                .as("no quote on or after maturity").isEqualTo("PRECLOSURE_DATE_INVALID");

        assertThat(balance(fd)).as("nothing moved").isEqualByComparingTo("5000.00");
        assertThat(errorCode(send(HttpMethod.GET, "/api/v1/accounts/" + savings + "/term/preclosure-quote", null)))
                .isEqualTo("NOT_A_TERM_DEPOSIT");
    }

    @Test
    @DisplayName("a closed term can't be closed again")
    void onlyOnce() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START);
        String close = "/api/v1/accounts/" + fd + "?command=prematureClose";
        assertThat(send(HttpMethod.POST, close, body("reason", "first")).getStatusCode().value()).isEqualTo(200);
        ResponseEntity<String> again = send(HttpMethod.POST, close, body("reason", "second"));
        assertThat(again.getStatusCode().value()).isEqualTo(409);
        assertThat(errorCode(again)).isEqualTo("TERM_NOT_RUNNING");
        assertThat(txCount(fd, "TERM_INTEREST_CREDIT")).isEqualTo(1);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** A funded 12-month USD deposit of 5,000 at 5 %, moved back so it started on {@code start}. */
    UUID runningDeposit(UUID customer, UUID funding, LocalDate start) {
        UUID fd = accountService.openAccount(new OpenAccountRequest(customer, USD_FD_PRODUCT, AccountType.FIXED_DEPOSIT,
                null, new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS,
                DepositAccountTerm.MaturityInstruction.HOLD, null)).id();
        accountService.approveAccount(fd);
        termDepositService.activate(fd, new TermDepositService.ActivateRequest(funding, null), "it");
        jdbc.update("""
                UPDATE deposit_account_terms SET start_date = ?, maturity_date = ?, interest_accrued_through = ?,
                       interest_accrued = 0 WHERE account_id = ?""", start, start.plusMonths(12), start, fd);
        jdbc.update("UPDATE accounts SET opened_date = ? WHERE id = ?", start, fd);
        return fd;
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Term', 'DEMO_ENC:Preclosure', 'DEMO_ENC:tp@example.com',
                        'DEMO_ENC:+234 000 000 0006', DATE '1990-01-01', 'ACTIVE', 'pr3c-it')""",
                id, "TP-" + id.toString().substring(0, 8));
        return id;
    }

    UUID savings(UUID customer, String balance) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'pr3c-it')""",
                id, "TP-SAV-" + id.toString().substring(0, 6), customer, USD_SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    String status(UUID account) {
        return jdbc.queryForObject("SELECT status FROM accounts WHERE id = ?", String.class, account);
    }

    int txCount(UUID account, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM transactions WHERE account_id = ? AND transaction_type = ?",
                Integer.class, account, type);
    }

    /** Debits minus credits on {@code glCode} for journals recorded against {@code account}. */
    BigDecimal glNet(UUID account, String glCode) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN je.entry_type = 'DEBIT' THEN je.amount ELSE -je.amount END), 0)
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = ?""", BigDecimal.class, account, glCode);
    }

    /** Journals recorded against {@code account} whose debits and credits differ. */
    int unbalancedJournals(UUID account) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT transaction_id FROM journal_entries WHERE entity_id = ? GROUP BY transaction_id
                    HAVING SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE -amount END) <> 0) unbalanced""",
                Integer.class, account);
    }

    static String error(Runnable call) {
        try {
            call.run();
            return null;
        } catch (CbaException e) {
            return e.getErrorCode();
        }
    }

    JsonNode data(ResponseEntity<String> response) throws Exception {
        assertThat(response.getStatusCode().value()).as(response.getBody()).isEqualTo(200);
        return json.readTree(response.getBody()).get("data");
    }

    String errorCode(ResponseEntity<String> response) throws Exception {
        return json.readTree(response.getBody()).get("errors").get(0).get("code").asText();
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
