package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.AccountType;
import com.cba.account.dto.OpenAccountRequest;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.TermDepositService;
import com.cba.account.term.TermInterestPayoutService;
import com.cba.account.term.TermMaturityService;
import com.cba.product.InterestPayoutFrequency;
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
 * demo product's 5 % (ACTUAL/365, 2-point pre-closure reduction), started 2026-06-21 for 12 months. Monthly payouts on
 * the 21st pay, in whole cents with 10 % tax: Jul 20.54 (2.05), Aug 21.24 (2.12), Sep 21.23 (2.12), Oct 20.55 (2.06),
 * Nov 21.23 (2.12) — 104.79 paid, 10.47 withheld.
 */
@DisplayName("Deposit open items P — term deposit interest paid out periodically")
class TermInterestPayoutIT extends AbstractIntegrationTest {

    static final UUID USD_FD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000003");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    static final LocalDate START = LocalDate.of(2026, 6, 21);

    @Autowired AccountService accountService;
    @Autowired TermDepositService termDepositService;
    @Autowired TermInterestPayoutService payoutService;
    @Autowired TermMaturityService maturityService;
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

    @Test
    @DisplayName("monthly: the nightly run pays what has accrued to the payout account, net of tax; a rerun pays nothing")
    void monthlyPayoutThroughTheNightlyRun() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START, InterestPayoutFrequency.MONTHLY, savings);

        assertThat(jobLauncher.run(interestJob, CobJobDefinition.parameters(LocalDate.of(2026, 7, 22))).getStatus())
                .isEqualTo(BatchStatus.COMPLETED);

        // 31 nights: 21.2329 accrued, 21.23 paid (whole cents; the 0.0029 waits), 10 % tax 2.12.
        assertThat(balance(savings)).isEqualByComparingTo("5019.11");
        assertThat(balance(fd)).as("the deposit stays its principal").isEqualByComparingTo("5000");
        assertThat(term(fd, "interest_paid")).isEqualByComparingTo("21.23");
        assertThat(term(fd, "interest_tax_withheld")).isEqualByComparingTo("2.12");
        assertThat(jdbc.queryForObject("SELECT interest_paid_through FROM deposit_account_terms WHERE account_id = ?",
                LocalDate.class, fd)).isEqualTo(LocalDate.of(2026, 7, 21));
        assertThat(glNet(fd, "2003")).as("only the fraction still owed").isEqualByComparingTo("-0.0029");
        assertThat(glNet(fd, "2600")).isEqualByComparingTo("-2.12");
        assertThat(glNet(fd, "2001")).as("funding DR 5,000, then the net payout CR 19.11 — both against the deposit")
                .isEqualByComparingTo("4980.89");
        assertThat(unbalancedJournals(fd)).isZero();
        assertThat(txCount(savings, "TERM_INTEREST_CREDIT")).isEqualTo(1);
        assertThat(txCount(savings, "WITHHOLDING_TAX")).isEqualTo(1);

        assertThat(jobLauncher.run(interestJob, CobJobDefinition.parameters(LocalDate.of(2026, 7, 22))).getStatus())
                .isEqualTo(BatchStatus.COMPLETED);
        assertThat(txCount(savings, "TERM_INTEREST_CREDIT")).as("a rerun pays nothing").isEqualTo(1);

        JsonNode term = data(send(HttpMethod.GET, "/api/v1/accounts/" + fd, null)).get("term");
        assertThat(term.get("interestPayout").asText()).isEqualTo("MONTHLY");
        assertThat(term.get("interestPayoutAccountId").asText()).isEqualTo(savings.toString());
        assertThat(term.get("interestPaid").decimalValue()).isEqualByComparingTo("21.23");
        assertThat(term.get("interestPaidThrough").asText()).isEqualTo("2026-07-21");
        assertThat(term.get("nextInterestPayoutDate").asText()).isEqualTo("2026-08-21");
    }

    @Test
    @DisplayName("maturity pays only what is still owed; 2003 ends at zero for the deposit")
    void maturityPaysTheRest() {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START, InterestPayoutFrequency.MONTHLY, savings);
        assertThat(payoutService.payDue(termId(fd), LocalDate.of(2026, 7, 21)).interest()).isEqualByComparingTo("20.54");

        LocalDate maturity = LocalDate.of(2026, 8, 10);
        jdbc.update("UPDATE deposit_account_terms SET maturity_date = ? WHERE account_id = ?", maturity, fd);
        TermMaturityService.Outcome matured = maturityService.mature(termId(fd), maturity);

        // 50 nights earn 34.2466; 20.54 went out on 21 July, so 13.7066 is paid now, 1.37 tax.
        assertThat(matured.interest()).isEqualByComparingTo("13.7066");
        assertThat(matured.withholdingTax()).isEqualByComparingTo("1.37");
        assertThat(balance(fd)).isEqualByComparingTo("5012.3366");
        assertThat(glNet(fd, "2003")).isEqualByComparingTo("0");
        assertThat(glNet(fd, "5002")).as("the expense is all the interest earned").isEqualByComparingTo("34.2466");
        assertThat(glNet(fd, "2600")).isEqualByComparingTo("-3.42");
        assertThat(unbalancedJournals(fd)).isZero();
    }

    @Test
    @DisplayName("a payout account that can't take money: the interest stays accrued and goes with the next payout")
    void blockedPayoutAccountKeepsTheInterest() {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START, InterestPayoutFrequency.MONTHLY, savings);
        jdbc.update("UPDATE accounts SET status = 'FROZEN' WHERE id = ?", savings);

        TermInterestPayoutService.Outcome kept = payoutService.payDue(termId(fd), LocalDate.of(2026, 7, 21));
        assertThat(kept.fallbackReason()).isEqualTo("PAYOUT_ACCOUNT_NOT_ACTIVE");
        assertThat(kept.interest()).isEqualByComparingTo("0");
        assertThat(balance(savings)).isEqualByComparingTo("5000");
        assertThat(term(fd, "interest_paid")).isEqualByComparingTo("0");
        assertThat(glNet(fd, "2003")).isEqualByComparingTo("-20.5479");
        assertThat(jdbc.queryForObject("""
                SELECT new_values->>'fallbackReason' FROM audit_log
                WHERE entity_id = ? AND action = 'TERM_INTEREST_PAID_OUT'""", String.class, fd.toString()))
                .isEqualTo("PAYOUT_ACCOUNT_NOT_ACTIVE");
        assertThat(payoutService.payDue(termId(fd), LocalDate.of(2026, 7, 21)).handled())
                .as("the payout date was handled: a rerun does nothing").isFalse();

        jdbc.update("UPDATE accounts SET status = 'ACTIVE' WHERE id = ?", savings);
        TermInterestPayoutService.Outcome next = payoutService.payDue(termId(fd), LocalDate.of(2026, 8, 21));
        assertThat(next.interest()).as("both months").isEqualByComparingTo("41.78");
        assertThat(next.withholdingTax()).isEqualByComparingTo("4.18");
        assertThat(balance(savings)).isEqualByComparingTo("5037.60");
        assertThat(unbalancedJournals(fd)).isZero();
    }

    @Test
    @DisplayName("pre-closure after monthly payouts: interest paid above the penal rate comes back, with its tax")
    void preclosureRecoversInterestPaidAbovePenalRate() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START, InterestPayoutFrequency.MONTHLY, savings);
        for (int month = 7; month <= 11; month++) {
            assertThat(payoutService.payDue(termId(fd), LocalDate.of(2026, month, 21)).handled()).isTrue();
        }
        // Five payouts at 5 %: 104.79 paid, 10.47 tax taken (see the class figures).
        assertThat(term(fd, "interest_paid")).isEqualByComparingTo("104.79");
        assertThat(term(fd, "interest_tax_withheld")).isEqualByComparingTo("10.47");

        JsonNode quote = data(send(HttpMethod.GET, "/api/v1/accounts/" + fd + "/term/preclosure-quote", null));
        // 183 days at the penal 3 % earn 75.2055: 29.5845 was paid too much; the tax on the penal interest is 7.52,
        // so 2.95 of the 10.47 taken comes back.
        assertThat(quote.get("interestPaid").decimalValue()).isEqualByComparingTo("75.2055");
        assertThat(quote.get("interestAlreadyPaid").decimalValue()).isEqualByComparingTo("104.79");
        assertThat(quote.get("interestRecovered").decimalValue()).isEqualByComparingTo("29.5845");
        assertThat(quote.get("withholdingTaxRefunded").decimalValue()).isEqualByComparingTo("2.95");
        assertThat(quote.get("withholdingTax").decimalValue()).isEqualByComparingTo("0");
        assertThat(quote.get("reversal").decimalValue()).isEqualByComparingTo("50.1370");
        assertThat(quote.get("payout").decimalValue()).isEqualByComparingTo("4973.3655");

        assertThat(send(HttpMethod.POST, "/api/v1/accounts/" + fd + "?command=prematureClose",
                body("reason", "customer needs the money")).getStatusCode().value()).isEqualTo(200);
        assertThat(balance(fd)).as("exactly what was quoted").isEqualByComparingTo("4973.3655");
        assertThat(glNet(fd, "2003")).isEqualByComparingTo("0");
        assertThat(glNet(fd, "5002")).as("the expense is the penal interest").isEqualByComparingTo("75.2055");
        assertThat(glNet(fd, "2600")).as("the tax the penal interest bears").isEqualByComparingTo("-7.52");
        assertThat(unbalancedJournals(fd)).isZero();
        assertThat(txCount(fd, "TERM_INTEREST_RECOVERY")).isEqualTo(1);
        assertThat(txCount(fd, "WITHHOLDING_TAX_REFUND")).isEqualTo(1);
        assertThat(term(fd, "interest_paid")).isEqualByComparingTo("75.2055");
        assertThat(term(fd, "interest_tax_withheld")).isEqualByComparingTo("7.52");
    }

    @Test
    @DisplayName("opening: a periodic payout must be offered by the product and paid to the customer's own account")
    void openingRules() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID stranger = savings(activeCustomer(), "10.00");

        assertThat(errorCode(open(customer, InterestPayoutFrequency.MONTHLY, null))).isEqualTo("PAYOUT_ACCOUNT_REQUIRED");
        assertThat(errorCode(open(customer, InterestPayoutFrequency.MONTHLY, stranger))).isEqualTo("INVALID_PAYOUT_ACCOUNT");
        jdbc.update("UPDATE deposit_products SET allowed_interest_payouts = '{AT_MATURITY}' WHERE id = ?", USD_FD_PRODUCT);
        try {
            assertThat(errorCode(open(customer, InterestPayoutFrequency.QUARTERLY, savings))).isEqualTo("PAYOUT_NOT_ALLOWED");
        } finally {
            jdbc.update("UPDATE deposit_products SET allowed_interest_payouts = '{AT_MATURITY,MONTHLY,QUARTERLY}' WHERE id = ?",
                    USD_FD_PRODUCT);
        }

        JsonNode opened = data(open(customer, InterestPayoutFrequency.QUARTERLY, savings));
        assertThat(opened.get("term").get("interestPayout").asText()).isEqualTo("QUARTERLY");
        assertThat(opened.get("term").get("nextInterestPayoutDate").isNull()).as("not started yet").isTrue();
        assertThat(data(open(customer, null, null)).get("term").get("interestPayout").asText()).isEqualTo("AT_MATURITY");

        JsonNode products = data(send(HttpMethod.GET, "/api/v1/deposit-products/" + USD_FD_PRODUCT, null));
        assertThat(products.get("allowedInterestPayouts").toString()).isEqualTo("[\"AT_MATURITY\",\"MONTHLY\",\"QUARTERLY\"]");
    }

    @Test
    @DisplayName("the payout can be changed with the maturity instruction; leaving it out keeps it")
    void changePayout() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID fd = runningDeposit(customer, savings, START);

        JsonNode changed = data(send(HttpMethod.PUT, "/api/v1/accounts/" + fd + "/term/maturity-instruction",
                body("maturityInstruction", "HOLD", "interestPayout", "QUARTERLY", "interestPayoutAccountId", savings)));
        assertThat(changed.get("term").get("interestPayout").asText()).isEqualTo("QUARTERLY");
        assertThat(changed.get("term").get("nextInterestPayoutDate").asText()).isEqualTo("2026-09-21");

        JsonNode kept = data(send(HttpMethod.PUT, "/api/v1/accounts/" + fd + "/term/maturity-instruction",
                body("maturityInstruction", "TRANSFER_TO_SAVINGS", "maturityTargetAccountId", savings)));
        assertThat(kept.get("term").get("interestPayout").asText()).as("a body from before P").isEqualTo("QUARTERLY");

        JsonNode back = data(send(HttpMethod.PUT, "/api/v1/accounts/" + fd + "/term/maturity-instruction",
                body("maturityInstruction", "HOLD", "interestPayout", "AT_MATURITY")));
        assertThat(back.get("term").get("interestPayout").asText()).isEqualTo("AT_MATURITY");
        assertThat(back.get("term").get("interestPayoutAccountId").isNull()).isTrue();
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    ResponseEntity<String> open(UUID customer, InterestPayoutFrequency payout, UUID payoutAccount) {
        return send(HttpMethod.POST, "/api/v1/accounts", body("customerId", customer, "productId", USD_FD_PRODUCT,
                "accountType", "FIXED_DEPOSIT", "depositAmount", 5000, "depositPeriod", 12, "depositPeriodType", "MONTHS",
                "maturityInstruction", "HOLD", "interestPayout", payout, "interestPayoutAccountId", payoutAccount));
    }

    UUID termId(UUID fd) {
        return jdbc.queryForObject("""
                SELECT id FROM deposit_account_terms WHERE account_id = ? AND status = 'ACTIVE'""", UUID.class, fd);
    }

    BigDecimal term(UUID fd, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM deposit_account_terms WHERE account_id = ?"
                + " ORDER BY created_at DESC LIMIT 1", BigDecimal.class, fd);
    }

    UUID runningDeposit(UUID customer, UUID funding, LocalDate start) {
        return runningDeposit(customer, funding, start, null, null);
    }

    /** A 12-month 5,000 USD fixed deposit funded from {@code funding}, with its term moved to start on {@code start}. */
    UUID runningDeposit(UUID customer, UUID funding, LocalDate start, InterestPayoutFrequency payout, UUID payoutAccount) {
        UUID fd = accountService.openAccount(new OpenAccountRequest(customer, USD_FD_PRODUCT, AccountType.FIXED_DEPOSIT,
                null, new BigDecimal("5000.00"), 12, LockInFrequencyType.MONTHS,
                DepositAccountTerm.MaturityInstruction.HOLD, null, null, payout, payoutAccount)).id();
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
        assertThat(response.getStatusCode().is2xxSuccessful()).as(response.getBody()).isTrue();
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
