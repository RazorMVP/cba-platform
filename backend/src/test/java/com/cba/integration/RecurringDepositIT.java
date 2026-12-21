package com.cba.integration;

import com.cba.account.AccountService;
import com.cba.account.term.DepositAccountTerm;
import com.cba.account.term.DepositAccountTermRepository;
import com.cba.account.term.TermDepositService;
import com.cba.account.term.TermPreclosureService;
import com.cba.cob.CobJobDefinition;
import com.cba.common.time.BankTime;
import com.cba.payment.PaymentService;
import com.cba.payment.dto.ReversePaymentRequest;
import com.cba.payment.dto.TransferRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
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
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * GL posting PR 3e — recurring deposits on the deposit-account engine
 * (plan docs/plans/2026-12-21-gl-pr3e-recurring-deposits.md, R1a–R6a).
 *
 * <p>Commit A pinned that RECURRING_DEPOSIT wasn't an account type. Now a recurring deposit opens with an instalment
 * and a term within its product's ranges; activation pays the first instalment; instalments come in by
 * {@code payInstalment} (own account or till), a counter deposit or a transfer, and no further than the schedule;
 * money can't leave while the term runs, not even by reversing a payment; missed instalments are derived from the
 * schedule; interest is earned on each payment from the day it arrived, and maturity and pre-closure pay what was
 * saved. Demo product "Monthly Savings Plan" (V81): USD, 6 %, ACTUAL days, 50–10,000 a month for 6–24 months,
 * pre-closure 2 points off.
 */
@DisplayName("PR 3e — recurring deposits")
class RecurringDepositIT extends AbstractIntegrationTest {

    static final UUID RD_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000009");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService accountService;
    @Autowired TermDepositService termDepositService;
    @Autowired TermPreclosureService termPreclosureService;
    @Autowired DepositAccountTermRepository termRepository;
    @Autowired PaymentService paymentService;
    @Autowired TransactionTemplate tx;
    @Autowired JobLauncher jobLauncher;
    @Autowired @Qualifier("termDepositMaturityBatchJob") Job maturityJob;

    @AfterEach
    void restore() {
        BankTime.useSystemClock();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("opening: an instalment and a term within the product's ranges, no renewal; 001-RCD- numbers")
    void opening() throws Exception {
        UUID customer = activeCustomer();
        assertThat(openError(customer, plan("49", 12, "HOLD"))).isEqualTo("AMOUNT_OUT_OF_RANGE");
        assertThat(openError(customer, plan("100", 3, "HOLD"))).isEqualTo("TERM_OUT_OF_RANGE");
        assertThat(openError(customer, plan("100", 12, "RENEW_PRINCIPAL_AND_INTEREST")))
                .isEqualTo("MATURITY_INSTRUCTION_NOT_ALLOWED");
        assertThat(openError(customer, plan("100", 12, "TRANSFER_TO_SAVINGS"))).isEqualTo("MATURITY_TARGET_REQUIRED");

        JsonNode opened = openJson(customer, plan("100", 12, "HOLD"));
        assertThat(opened.get("accountNumber").asText()).startsWith("001-RCD-");
        assertThat(opened.get("accountType").asText()).isEqualTo("RECURRING_DEPOSIT");
        JsonNode term = opened.get("term");
        assertThat(term.get("status").asText()).isEqualTo("PENDING");
        assertThat(term.get("instalmentAmount").decimalValue()).isEqualByComparingTo("100");
        assertThat(term.get("recurringFrequency").asInt()).isEqualTo(1);
        assertThat(term.get("recurringFrequencyType").asText()).isEqualTo("MONTHS");
        assertThat(term.get("instalmentsTotal").asInt()).as("12 monthly instalments, projected").isEqualTo(12);
        assertThat(term.get("totalPaidIn").decimalValue()).isEqualByComparingTo("0");
        assertThat(term.get("bookedRate").decimalValue()).isEqualByComparingTo("6");
    }

    @Test
    @DisplayName("products: a recurring product needs a frequency; no other product type takes one")
    void productRules() throws Exception {
        String sn = "R" + UUID.randomUUID().toString().substring(0, 3).toUpperCase();
        assertThat(productError(body("name", "RD " + sn, "shortName", sn, "accountType", "RECURRING_DEPOSIT",
                "currencyCode", "USD", "interestRate", 5))).isEqualTo("RECURRING_FREQUENCY_REQUIRED");
        assertThat(productError(body("name", "RD " + sn, "shortName", sn, "accountType", "RECURRING_DEPOSIT",
                "currencyCode", "USD", "interestRate", 5, "recurringFrequency", 1, "recurringFrequencyType", "YEARS")))
                .isEqualTo("RECURRING_FREQUENCY_REQUIRED");
        assertThat(productError(body("name", "Sav " + sn, "shortName", sn, "accountType", "SAVINGS",
                "currencyCode", "USD", "interestRate", 1, "recurringFrequency", 1, "recurringFrequencyType", "MONTHS")))
                .isEqualTo("FREQUENCY_ONLY_FOR_RECURRING_DEPOSIT");
        ResponseEntity<String> ok = send(HttpMethod.POST, "/api/v1/deposit-products", body("name", "RD " + sn,
                "shortName", sn, "accountType", "RECURRING_DEPOSIT", "currencyCode", "USD", "interestRate", 5,
                "recurringFrequency", 2, "recurringFrequencyType", "WEEKS", "minDepositAmount", 10));
        assertThat(ok.getStatusCode().value()).as(ok.getBody()).isIn(200, 201);
        JsonNode product = json.readTree(ok.getBody()).get("data");
        assertThat(product.get("recurringFrequency").asInt()).isEqualTo(2);
        assertThat(product.get("recurringFrequencyType").asText()).isEqualTo("WEEKS");
    }

    @Test
    @DisplayName("instalments come in by payInstalment, a counter deposit or a transfer — no further than the schedule; nothing goes out")
    void instalments() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID rd = approved(customer, "100", 12);

        JsonNode active = command(rd, "activate", body("fundingAccountId", savings));
        LocalDate today = BankTime.today();
        assertThat(active.get("balance").decimalValue()).as("the first instalment").isEqualByComparingTo("100");
        assertThat(active.get("term").get("instalmentsPaid").asInt()).isEqualTo(1);
        assertThat(active.get("term").get("nextDueDate").asText()).isEqualTo(today.plusMonths(1).toString());
        assertThat(glNet(rd, "2002")).as("a time deposit").isEqualByComparingTo("-100");

        command(rd, "payInstalment", body("fundingAccountId", savings));
        accountService.deposit(rd, new BigDecimal("100"), "counter", "it");
        UUID payment = paymentService.transfer(new TransferRequest(savings, rd, new BigDecimal("100"), "standing order", null), "it").id();

        JsonNode after = getJson("/api/v1/accounts/" + rd);
        assertThat(after.get("balance").decimalValue()).isEqualByComparingTo("400");
        assertThat(after.get("term").get("totalPaidIn").decimalValue()).isEqualByComparingTo("400");
        assertThat(after.get("term").get("principal").decimalValue()).as("principal = paid in").isEqualByComparingTo("400");
        assertThat(after.get("term").get("instalmentsPaid").asInt()).as("three paid ahead").isEqualTo(4);
        assertThat(after.get("term").get("instalmentsMissed").asInt()).isZero();
        assertThat(after.get("term").get("nextDueDate").asText()).isEqualTo(today.plusMonths(4).toString());
        assertThat(contributions(rd)).isEqualTo(4);
        assertThat(balance(savings)).isEqualByComparingTo("9700.00");

        assertThat(commandError(rd, "payInstalment", body("fundingAccountId", savings, "amount", 801)))
                .as("12 × 100 − 400 = 800 left").isEqualTo("EXCEEDS_SCHEDULE");
        assertThat(errorOf(() -> accountService.deposit(rd, new BigDecimal("801"), "too much", "it"))).isEqualTo("EXCEEDS_SCHEDULE");
        assertThat(errorOf(() -> accountService.withdraw(rd, BigDecimal.TEN, "w", "it"))).isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(errorOf(() -> paymentService.transfer(new TransferRequest(rd, savings, BigDecimal.TEN, "out", null), "it")))
                .isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(errorOf(() -> paymentService.reversePayment(payment, new ReversePaymentRequest("mistake"), "it")))
                .as("a reversal would take the instalment back out").isEqualTo("TERM_DEPOSIT_LOCKED");
        assertThat(balance(rd)).isEqualByComparingTo("400");

        JsonNode schedule = getJson("/api/v1/accounts/" + rd + "/term/schedule");
        assertThat(schedule.get("instalmentsTotal").asInt()).isEqualTo(12);
        assertThat(schedule.get("remaining").decimalValue()).isEqualByComparingTo("800");
        assertThat(schedule.get("instalments").get(3).get("status").asText()).isEqualTo("PAID");
        assertThat(schedule.get("instalments").get(4).get("status").asText()).isEqualTo("UPCOMING");
        assertThat(schedule.get("instalments").get(11).get("dueDate").asText()).isEqualTo(today.plusMonths(11).toString());
        assertThat(unbalancedJournals(rd)).isZero();
    }

    @Test
    @DisplayName("an instalment in cash goes through the cashier's own till")
    void tillInstalment() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "1000.00");
        UUID rd = approved(customer, "100", 12);
        command(rd, "activate", body("fundingAccountId", savings));

        TillFixture.Cashier ada = TillFixture.cashier(jdbc, "rd");
        UUID till = TillFixture.openTill(jdbc, ada.staffId().toString(), "USD");
        ada.signIn();
        termDepositService.payInstalment(rd, new TermDepositService.PayInstalmentRequest(null, null, till), "it");

        assertThat(balance(rd)).isEqualByComparingTo("200");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM cash_transactions WHERE session_id = ? AND created_by = ?",
                Integer.class, till, ada.username())).isEqualTo(1);
        assertThat(lastTxType(rd)).isEqualTo("RECURRING_DEPOSIT_INSTALMENT");
    }

    @Test
    @DisplayName("a missed instalment is derived from the schedule; a late payment settles the oldest first")
    void missedInstalments() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "10000.00");
        UUID rd = approved(customer, "100", 12);
        command(rd, "activate", body("fundingAccountId", savings));
        LocalDate start = BankTime.today();

        // Two months and a day later: instalments 2 and 3 have passed unpaid.
        at(start.plusMonths(2).plusDays(1));
        JsonNode term = getJson("/api/v1/accounts/" + rd).get("term");
        assertThat(term.get("instalmentsMissed").asInt()).isEqualTo(2);
        assertThat(term.get("amountOverdue").decimalValue()).isEqualByComparingTo("200");
        assertThat(term.get("nextDueDate").asText()).isEqualTo(start.plusMonths(3).toString());

        command(rd, "payInstalment", body("fundingAccountId", savings));
        term = getJson("/api/v1/accounts/" + rd).get("term");
        assertThat(term.get("instalmentsMissed").asInt()).as("the late payment settled instalment 2").isEqualTo(1);
        assertThat(term.get("amountOverdue").decimalValue()).isEqualByComparingTo("100");
        JsonNode rows = getJson("/api/v1/accounts/" + rd + "/term/schedule").get("instalments");
        assertThat(rows.get(1).get("status").asText()).isEqualTo("PAID");
        assertThat(rows.get(2).get("status").asText()).isEqualTo("MISSED");
        assertThat(rows.get(3).get("status").asText()).isEqualTo("UPCOMING");
    }

    @Test
    @DisplayName("interest on each payment from the day it arrived, DR 5002 / CR 2003; a rerun posts nothing")
    void accrualPerPayment() throws Exception {
        UUID rd = backdatedPlan("HOLD", null);

        // 100 from 1 Jan, 150 from 1 Feb to 1 Mar 2026 at 6 % (365 days):
        // 100 × 0.06 × 59/365 = 0.969863 + 150 × 0.06 × 28/365 = 0.690411 → 1.6603
        assertThat(accrue(rd, LocalDate.of(2026, 3, 1))).isEqualByComparingTo("1.6603");
        assertThat(glNet(rd, "2003")).isEqualByComparingTo("-1.6603");
        assertThat(glNet(rd, "5002")).isEqualByComparingTo("1.6603");
        assertThat(accrue(rd, LocalDate.of(2026, 3, 1))).as("rerun").isEqualByComparingTo("0");
        assertThat(unbalancedJournals(rd)).isZero();
    }

    @Test
    @DisplayName("pre-closure: the quote is what is paid — each payment at the penal rate, principal in full")
    void preclosure() throws Exception {
        UUID savings = savings(activeCustomer(), "0.00");
        UUID customer = customerOf(savings);
        UUID rd = backdatedPlan("HOLD", null, customer);
        at(LocalDate.of(2026, 6, 1));

        // booked 6 %: 100 × 151/365 + 150 × 120/365 → 5.4411; penal 4 % → 3.6274; WHT 10 % → 0.36
        TermPreclosureService.PreclosureQuote quote = termPreclosureService.quote(rd, null);
        assertThat(quote.interestAtBookedRate()).isEqualByComparingTo("5.4411");
        assertThat(quote.penalRate()).isEqualByComparingTo("4");
        assertThat(quote.interestPaid()).isEqualByComparingTo("3.6274");
        assertThat(quote.withholdingTax()).isEqualByComparingTo("0.36");
        assertThat(quote.payout()).as("250 + 3.6274 − 0.36").isEqualByComparingTo("253.2674");

        command(rd, "prematureClose", body("reason", "Customer needs the funds", "targetAccountId", savings));
        assertThat(balance(savings)).isEqualByComparingTo(quote.payout());
        assertThat(balance(rd)).isEqualByComparingTo("0");
        assertThat(termStatus(rd)).isEqualTo("PRE_CLOSED");
        assertThat(glNet(rd, "2003")).as("accrued, reversed down to the penal rate, paid").isEqualByComparingTo("0");
        assertThat(unbalancedJournals(rd)).isZero();
    }

    @Test
    @DisplayName("maturity pays what was saved plus interest, net of WHT: HOLD keeps it, TRANSFER moves it and closes")
    void maturity() throws Exception {
        UUID customer = activeCustomer();
        UUID savings = savings(customer, "1000.00");
        UUID held = maturingPlan(customer, savings, "HOLD", null);
        UUID moved = maturingPlan(customer, savings, "TRANSFER_TO_SAVINGS", savings);
        BigDecimal savingsBefore = balance(savings);

        assertThat(jobLauncher.run(maturityJob, CobJobDefinition.parameters(LocalDate.of(2026, 12, 21))).getStatus())
                .isEqualTo(BatchStatus.COMPLETED);

        // One instalment of 100 held a full year at 6 % = 6.00; WHT 0.60.
        assertThat(termStatus(held)).isEqualTo("MATURED");
        assertThat(balance(held)).isEqualByComparingTo("105.40");
        assertThat(glNet(held, "2600")).isEqualByComparingTo("-0.60");
        assertThat(balance(moved)).isEqualByComparingTo("0");
        assertThat(status(moved)).isEqualTo("CLOSED");
        assertThat(balance(savings).subtract(savingsBefore)).isEqualByComparingTo("105.40");
        assertThat(unbalancedJournals(held)).isZero();
        assertThat(unbalancedJournals(moved)).isZero();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    static Map<String, Object> plan(String instalment, int months, String instruction) {
        return body("instalmentAmount", new BigDecimal(instalment), "depositPeriod", months, "depositPeriodType", "MONTHS",
                "maturityInstruction", instruction);
    }

    UUID approved(UUID customer, String instalment, int months) throws Exception {
        UUID rd = UUID.fromString(openJson(customer, plan(instalment, months, "HOLD")).get("id").asText());
        command(rd, "approve", null);
        return rd;
    }

    /** A plan of 100 paid 1 Jan 2026 and 150 paid 1 Feb 2026, running 1 Jan 2026 → 1 Jan 2027. */
    UUID backdatedPlan(String instruction, UUID target) throws Exception {
        return backdatedPlan(instruction, target, activeCustomer());
    }

    UUID backdatedPlan(String instruction, UUID target, UUID customer) throws Exception {
        UUID funding = savings(customer, "1000.00");
        Map<String, Object> p = plan("100", 12, instruction);
        if (target != null) p.put("maturityTargetAccountId", target);
        UUID rd = UUID.fromString(openJson(customer, p).get("id").asText());
        command(rd, "approve", null);
        command(rd, "activate", body("fundingAccountId", funding));
        command(rd, "payInstalment", body("fundingAccountId", funding, "amount", 150));
        jdbc.update("""
                UPDATE deposit_account_terms SET start_date = DATE '2026-01-01', maturity_date = DATE '2027-01-01',
                       interest_accrued_through = DATE '2026-01-01', interest_accrued = 0 WHERE account_id = ?""", rd);
        jdbc.update("""
                UPDATE term_deposit_contributions c SET paid_on = CASE WHEN c.amount = 100 THEN DATE '2026-01-01'
                                                                       ELSE DATE '2026-02-01' END
                FROM deposit_account_terms t WHERE t.id = c.term_id AND t.account_id = ?""", rd);
        return rd;
    }

    /** One instalment of 100, running 21 Dec 2025 → 21 Dec 2026. */
    UUID maturingPlan(UUID customer, UUID funding, String instruction, UUID target) throws Exception {
        Map<String, Object> p = plan("100", 12, instruction);
        if (target != null) p.put("maturityTargetAccountId", target);
        UUID rd = UUID.fromString(openJson(customer, p).get("id").asText());
        command(rd, "approve", null);
        command(rd, "activate", body("fundingAccountId", funding));
        jdbc.update("""
                UPDATE deposit_account_terms SET start_date = DATE '2025-12-21', maturity_date = DATE '2026-12-21',
                       interest_accrued_through = DATE '2025-12-21', interest_accrued = 0 WHERE account_id = ?""", rd);
        jdbc.update("""
                UPDATE term_deposit_contributions c SET paid_on = DATE '2025-12-21'
                FROM deposit_account_terms t WHERE t.id = c.term_id AND t.account_id = ?""", rd);
        return rd;
    }

    BigDecimal accrue(UUID rd, LocalDate through) {
        return tx.execute(s -> termDepositService.accrueThrough(termRepository.findFirstByAccountIdAndStatusIn(rd,
                List.of(DepositAccountTerm.Status.ACTIVE)).orElseThrow(), through));
    }

    static void at(LocalDate day) {
        BankTime.useClock(Clock.fixed(day.atTime(LocalTime.NOON).atZone(BankTime.zone()).toInstant(), BankTime.zone()));
    }

    JsonNode openJson(UUID customer, Map<String, Object> extra) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", openBody(customer, extra));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isIn(200, 201);
        return json.readTree(r.getBody()).get("data");
    }

    String openError(UUID customer, Map<String, Object> extra) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts", openBody(customer, extra));
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    String productError(Map<String, Object> product) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/deposit-products", product);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(400);
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    static Map<String, Object> openBody(UUID customer, Map<String, Object> extra) {
        Map<String, Object> b = body("customerId", customer, "productId", RD_PRODUCT, "accountType", "RECURRING_DEPOSIT");
        b.putAll(extra);
        return b;
    }

    JsonNode command(UUID account, String command, Object body) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts/" + account + "?command=" + command, body);
        assertThat(r.getStatusCode().value()).as(command + " " + r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data");
    }

    String commandError(UUID account, String command, Object body) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.POST, "/api/v1/accounts/" + account + "?command=" + command, body);
        assertThat(r.getStatusCode().is4xxClientError()).as(command + " " + r.getBody()).isTrue();
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
    }

    JsonNode getJson(String path) throws Exception {
        ResponseEntity<String> r = send(HttpMethod.GET, path, null);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(200);
        return json.readTree(r.getBody()).get("data");
    }

    String errorOf(Runnable call) {
        try {
            call.run();
            return null;
        } catch (com.cba.common.exception.CbaException e) {
            return e.getErrorCode();
        }
    }

    /** Debits minus credits on {@code glCode} for journals recorded against {@code account}. */
    BigDecimal glNet(UUID account, String glCode) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN je.entry_type = 'DEBIT' THEN je.amount ELSE -je.amount END), 0)
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = ?""", BigDecimal.class, account, glCode);
    }

    int unbalancedJournals(UUID account) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT transaction_id FROM journal_entries WHERE entity_id = ? GROUP BY transaction_id
                    HAVING SUM(CASE WHEN entry_type = 'DEBIT' THEN amount ELSE -amount END) <> 0) unbalanced""",
                Integer.class, account);
    }

    int contributions(UUID account) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM term_deposit_contributions c JOIN deposit_account_terms t ON t.id = c.term_id
                WHERE t.account_id = ?""", Integer.class, account);
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    String status(UUID account) {
        return jdbc.queryForObject("SELECT status FROM accounts WHERE id = ?", String.class, account);
    }

    String termStatus(UUID account) {
        return jdbc.queryForObject("SELECT status FROM deposit_account_terms WHERE account_id = ? ORDER BY created_at DESC LIMIT 1",
                String.class, account);
    }

    String lastTxType(UUID account) {
        return jdbc.queryForObject("SELECT transaction_type FROM transactions WHERE account_id = ? ORDER BY transaction_date DESC LIMIT 1",
                String.class, account);
    }

    UUID customerOf(UUID account) {
        return jdbc.queryForObject("SELECT customer_id FROM accounts WHERE id = ?", UUID.class, account);
    }

    UUID activeCustomer() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Recurring', 'DEMO_ENC:Deposit', 'DEMO_ENC:rd@example.com',
                        'DEMO_ENC:+234 000 000 0005', DATE '1990-01-01', 'ACTIVE', 'pr3e-it')""",
                id, "RD-" + id.toString().substring(0, 8));
        return id;
    }

    UUID savings(UUID customer, String balance) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', ?, 'USD', DATE '2025-01-01', 'pr3e-it')""",
                id, "RD-SAV-" + id.toString().substring(0, 6), customer, USD_SAVINGS_PRODUCT, new BigDecimal(balance));
        return id;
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
