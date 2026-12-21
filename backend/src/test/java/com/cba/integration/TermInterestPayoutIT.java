package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.cob.CobJobDefinition;
import com.cba.common.time.BankTime;
import com.cba.product.LockInFrequencyType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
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
 * Deposit open items P (plan {@code docs/plans/2026-12-21-deposit-open-items.md}, P1a–P3a): a term deposit's interest
 * paid out monthly or quarterly instead of at maturity, over HTTP and PostgreSQL. Each deposit is 5,000 USD at the
 * demo product's 5 % (ACTUAL/365, 2-point pre-closure reduction), started 2026-06-21 for 12 months.
 */
@DisplayName("Deposit open items P — term deposit interest paid out periodically")
class TermInterestPayoutIT extends AbstractIntegrationTest {

    static final UUID USD_FD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000003");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    static final LocalDate START = LocalDate.of(2026, 6, 21);

    @Autowired AccountService accountService;
    @Autowired TermDepositService termDepositService;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JobLauncher jobLauncher;
    @Autowired @Qualifier("interestAccrualBatchJob") Job interestJob;

    @BeforeEach
    void pinTheBankDay() {
        BankTime.useClock(Clock.fixed(Instant.parse("2026-12-21T11:00:00Z"), LAGOS));
    }

    @AfterEach
    void releaseTheClock() {
        BankTime.useSystemClock(LAGOS);
    }

    @Test
    @DisplayName("paid at maturity (every deposit before P): the nightly run only accrues, nothing is paid before maturity")
    void atMaturityAccruesOnly() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START);

        assertThat(jobLauncher.run(interestJob, CobJobDefinition.parameters(LocalDate.of(2026, 7, 22))).getStatus())
                .isEqualTo(BatchStatus.COMPLETED);

        // 5,000 × 5 % × 31 / 365, from the start date to the night accrued through.
        assertThat(jdbc.queryForObject("SELECT interest_accrued FROM deposit_account_terms WHERE account_id = ?",
                BigDecimal.class, fd)).isEqualByComparingTo("21.2329");
        assertThat(glNet(fd, "2003")).as("owed, not paid").isEqualByComparingTo("-21.2329");
        assertThat(balance(fd)).isEqualByComparingTo("5000");
        assertThat(balance(savings)).isEqualByComparingTo("5000");
        assertThat(txCount(savings, "TERM_INTEREST_CREDIT")).isZero();
        assertThat(txCount(fd, "TERM_INTEREST_CREDIT")).isZero();
        assertThat(unbalancedJournals(fd)).isZero();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /** A 12-month 5,000 USD fixed deposit funded from {@code funding}, with its term moved to start on {@code start}. */
    UUID runningDeposit(UUID customer, UUID funding, LocalDate start) {
        UUID fd = accountService.openAccount(new OpenAccountRequest(customer, USD_FD_PRODUCT, AccountType.FIXED_DEPOSIT,
                null, new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS,
                DepositAccountTerm.MaturityInstruction.HOLD, null)).id();
        accountService.approveAccount(fd);
        termDepositService.activate(fd, new TermDepositService.ActivateRequest(funding, null), "it");
        moveStart(fd, start);
        return fd;
    }

    void moveStart(UUID fd, LocalDate start) {
        jdbc.update("""
                UPDATE deposit_account_terms SET start_date = ?, maturity_date = ?, interest_accrued_through = ?,
                       interest_accrued = 0 WHERE account_id = ?""", start, start.plusMonths(12), start, fd);
        jdbc.update("UPDATE accounts SET opened_date = ? WHERE id = ?", start, fd);
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Term', 'DEMO_ENC:Payout', 'DEMO_ENC:tip@example.com',
                        'DEMO_ENC:+234 000 000 0007', DATE '1990-01-01', 'ACTIVE', 'p-it')""",
                id, "TIP-" + id.toString().substring(0, 8));
        return id;
    }

    UUID savings(UUID customer, String balance) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'p-it')""",
                id, "TIP-SAV-" + id.toString().substring(0, 6), customer, USD_SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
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
