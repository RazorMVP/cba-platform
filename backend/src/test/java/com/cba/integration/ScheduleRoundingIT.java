package com.cba.integration;

import com.cba.common.time.BankTime;
import com.cba.loan.LoanAccrualService;
import com.cba.loan.LoanService;
import com.cba.loan.ScheduleRounding;
import com.cba.loan.dto.LoanApplicationRequest;
import com.cba.loan.dto.LoanRepaymentRequest;
import com.cba.loan.dto.WaiveInterestRequest;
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

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L.1: every amount a borrower is asked to pay on a loan is a whole minor unit. Loans disbursed before L.1 hold
 * instalments to 4 decimal places (made here by adding 0.0043 to each instalment's interest, as the old engine left
 * them); {@code POST /api/v1/loans/schedule-rounding} makes them whole without touching principal, taking back interest
 * accrued above the new figures. Before L.1 a whole-kobo payment of an instalment left it partly paid for ever.
 */
class ScheduleRoundingIT extends AbstractIntegrationTest {

    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    static final UUID DEMO_CUSTOMER = UUID.fromString("30000000-0000-0000-0000-000000000001");
    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");
    static final BigDecimal LEGACY = new BigDecimal("0.0043");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired LoanService loanService;
    @Autowired LoanAccrualService loanAccrualService;
    @Autowired ScheduleRounding scheduleRounding;

    @AfterEach
    void systemClock() {
        BankTime.useSystemClock(LAGOS);
    }

    @Test
    @DisplayName("new loans: every instalment is a whole minor unit and the principal adds up exactly")
    void newLoanIsWhole() {
        UUID loan = disbursed();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM loan_repayment_schedule WHERE loan_id = ?
                  AND (principal_due <> ROUND(principal_due, 2) OR interest_due <> ROUND(interest_due, 2)
                       OR total_due <> ROUND(total_due, 2))""", Integer.class, loan)).isZero();
        assertThat(jdbc.queryForObject("SELECT SUM(principal_due) FROM loan_repayment_schedule WHERE loan_id = ?",
                BigDecimal.class, loan)).isEqualByComparingTo("1200.00");
    }

    @Test
    @DisplayName("running loans: dry run changes nothing; the run makes every unpaid amount whole, an instalment paid in whole kobo settles, over-accrued interest is taken back, a second run is a no-op, and the loan can be paid off in whole kobo")
    void runningLoansMadeWhole() throws Exception {
        UUID unpaid = legacyLoan();   // instalment 1 fully accrued at 4 dp, nothing paid
        UUID paid = legacyLoan();     // instalment 1 paid "in full" in whole cents: 0.0043 of principal left over
        BigDecimal firstTotal = instalment(paid, 1, "total_due");
        loanService.makeRepayment(paid, new LoanRepaymentRequest(firstTotal.setScale(2, RoundingMode.FLOOR), null, "ACCOUNT", null, null));
        assertThat(status(paid, 1)).as("before L.1: a whole-cent payment leaves the instalment partly paid")
                .isEqualTo("PARTIALLY_PAID");
        BigDecimal outstanding = loanColumn(paid, "outstanding_balance");
        BigDecimal interestDue = instalment(unpaid, 1, "interest_due");

        // Dry run: reported, nothing written.
        JsonNode dry = ok(HttpMethod.POST, "/api/v1/loans/schedule-rounding?dryRun=true");
        assertThat(dry.get("dryRun").asBoolean()).isTrue();
        assertThat(dry.get("loansChanged").asInt()).isGreaterThanOrEqualTo(2);
        assertThat(texts(dry.get("totals"), "currencyCode")).contains("USD");
        assertThat(instalment(unpaid, 1, "interest_due")).isEqualByComparingTo(interestDue);
        assertThat(roundingJournals(unpaid)).isZero();

        // The run.
        JsonNode run = ok(HttpMethod.POST, "/api/v1/loans/schedule-rounding?dryRun=false");
        assertThat(run.get("dryRun").asBoolean()).isFalse();
        for (UUID loan : List.of(unpaid, paid)) {
            assertThat(fractionalUnpaid(loan)).as("every unpaid instalment total is whole").isZero();
            assertThat(unpaidPrincipal(loan)).as("principal never changes").isEqualByComparingTo(loanColumn(loan, "outstanding_balance"));
            assertThat(netDebit(loan, "1101")).as("1101 = accrued − paid − waived").isEqualByComparingTo(receivable(loan));
        }
        assertThat(instalment(unpaid, 1, "interest_due")).isEqualByComparingTo(interestDue.subtract(LEGACY));
        assertThat(roundingJournals(unpaid)).as("the over-accrued 0.0043 taken back").isEqualTo(1);
        assertThat(rndaCredit(unpaid, "1101")).isEqualByComparingTo(LEGACY);
        assertThat(status(paid, 1)).isEqualTo("PAID");
        assertThat(loanColumn(paid, "outstanding_balance")).isEqualByComparingTo(outstanding);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM audit_log WHERE entity_type = 'LOAN' AND entity_id = ? AND action = 'SCHEDULE_ROUNDED'""",
                Integer.class, unpaid.toString())).isEqualTo(1);

        // A second run changes nothing.
        String before = snapshot(unpaid) + snapshot(paid);
        int journals = journalCount(unpaid) + journalCount(paid);
        ok(HttpMethod.POST, "/api/v1/loans/schedule-rounding?dryRun=false");
        assertThat(snapshot(unpaid) + snapshot(paid)).isEqualTo(before);
        assertThat(journalCount(unpaid) + journalCount(paid)).isEqualTo(journals);

        // Paying each instalment's whole amount closes the loan.
        jdbc.update("UPDATE accounts SET balance = 100000 WHERE id = (SELECT linked_account_id FROM loans WHERE id = ?)", paid);
        for (Map<String, Object> row : jdbc.queryForList("""
                SELECT principal_due - principal_paid + interest_due - interest_paid - interest_waived + fees_due - fees_paid AS unpaid
                FROM loan_repayment_schedule WHERE loan_id = ? AND status NOT IN ('PAID', 'WAIVED') ORDER BY installment_no""", paid)) {
            BigDecimal amount = (BigDecimal) row.get("unpaid");
            if (amount.signum() > 0) {
                loanService.makeRepayment(paid, new LoanRepaymentRequest(amount, null, "ACCOUNT", null, null));
            }
        }
        assertThat(jdbc.queryForObject("SELECT status FROM loans WHERE id = ?", String.class, paid))
                .isEqualTo("CLOSED_OBLIGATIONS_MET");
    }

    @Test
    @DisplayName("a non-performing loan's over-accrued interest is taken back from suspense (2200), not income")
    void nonPerformingFromSuspense() {
        UUID loan = legacyLoan();
        BigDecimal accrued = jdbc.queryForObject(
                "SELECT SUM(interest_accrued) FROM loan_repayment_schedule WHERE loan_id = ?", BigDecimal.class, loan);
        jdbc.update("UPDATE loans SET non_performing = TRUE, interest_in_suspense = ? WHERE id = ?", accrued, loan);

        scheduleRounding.run(false);

        assertThat(rndaDebit(loan, "2200")).isEqualByComparingTo(LEGACY);
        assertThat(loanColumn(loan, "interest_in_suspense")).isEqualByComparingTo(accrued.subtract(LEGACY));
        assertThat(fractionalUnpaid(loan)).isZero();
    }

    @Test
    @DisplayName("a written-off loan's schedule (its legal debt) is made whole with no journal")
    void writtenOffNoJournal() {
        UUID loan = legacyLoan();
        jdbc.update("UPDATE loans SET status = 'WRITTEN_OFF' WHERE id = ?", loan);

        scheduleRounding.run(false);

        assertThat(fractionalUnpaid(loan)).isZero();
        assertThat(roundingJournals(loan)).isZero();
    }

    @Test
    @DisplayName("an interest waiver (scope ALL) mid-period leaves whole amounts")
    void waiverLeavesWhole() {
        UUID loan = disbursed();
        LocalDate later = BankTime.today().plusDays(10);
        BankTime.useClock(Clock.fixed(later.atTime(LocalTime.NOON).atZone(LAGOS).toInstant(), LAGOS));
        loanAccrualService.runCloseOfBusiness(loan, later);
        assertThat(instalment(loan, 1, "interest_accrued").stripTrailingZeros().scale())
                .as("the accrued interest the waiver leaves on the schedule has 4 decimal places").isGreaterThan(2);

        loanService.waiveInterest(loan, new WaiveInterestRequest("L.1 test", WaiveInterestRequest.Scope.ALL, later, null));

        assertThat(fractionalUnpaid(loan)).isZero();
    }

    @Test
    @DisplayName("a payment or a principal with more decimal places than the currency is refused")
    void fractionsRefused() throws Exception {
        UUID loan = disbursed();
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/repayments",
                body("amount", new BigDecimal("10.005"), "paymentMethod", "ACCOUNT"), 400)).isEqualTo("INVALID_AMOUNT");
        assertThat(error(HttpMethod.POST, "/api/v1/loans", body("customerId", DEMO_CUSTOMER, "productId", USD_LOAN_PRODUCT,
                "linkedAccountId", account(), "principalAmount", new BigDecimal("1200.005"), "termMonths", 12), 400))
                .isEqualTo("INVALID_AMOUNT");
    }

    @Test
    @DisplayName("one run at a time: while the lock is held, a run is refused with 409 ROUNDING_RUNNING")
    void oneRunAtATime() throws Exception {
        try (Connection con = dataSource.getConnection(); Statement st = con.createStatement()) {
            st.execute("SELECT pg_advisory_lock(hashtext('loan-schedule-rounding'))");
            try {
                assertThat(error(HttpMethod.POST, "/api/v1/loans/schedule-rounding?dryRun=true", null, 409))
                        .isEqualTo("ROUNDING_RUNNING");
            } finally {
                st.execute("SELECT pg_advisory_unlock(hashtext('loan-schedule-rounding'))");
            }
        }
        ok(HttpMethod.POST, "/api/v1/loans/schedule-rounding?dryRun=true");
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    UUID disbursed() {
        UUID loan = loanService.applyForLoan(new LoanApplicationRequest(
                DEMO_CUSTOMER, USD_LOAN_PRODUCT, account(), new BigDecimal("1200.00"), 12, "rounding-it")).id();
        loanService.approveLoan(loan, "it");
        loanService.disburseLoan(loan);
        return loan;
    }

    /** A loan as the pre-L.1 engine left it: 4-dp interest on every instalment, instalment 1 fully accrued. */
    UUID legacyLoan() {
        UUID loan = disbursed();
        jdbc.update("UPDATE loan_repayment_schedule SET interest_due = interest_due + ?, total_due = total_due + ? WHERE loan_id = ?",
                LEGACY, LEGACY, loan);
        LocalDate firstDue = jdbc.queryForObject(
                "SELECT due_date FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1", LocalDate.class, loan);
        loanAccrualService.runCloseOfBusiness(loan, firstDue);
        assertThat(instalment(loan, 1, "interest_accrued")).isEqualByComparingTo(instalment(loan, 1, "interest_due"));
        return loan;
    }

    UUID account() {
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 100.00, 'USD', DATE '2025-01-01', 'rounding-it')""",
                account, "RND-SAV-" + account.toString().substring(0, 6), DEMO_CUSTOMER, SAVINGS_PRODUCT);
        return account;
    }

    BigDecimal instalment(UUID loan, int no, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = ?",
                BigDecimal.class, loan, no);
    }

    String status(UUID loan, int no) {
        return jdbc.queryForObject("SELECT status FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = ?",
                String.class, loan, no);
    }

    BigDecimal loanColumn(UUID loan, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM loans WHERE id = ?", BigDecimal.class, loan);
    }

    int fractionalUnpaid(UUID loan) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM (SELECT principal_due - principal_paid + interest_due - interest_paid - interest_waived
                                             + fees_due - fees_paid AS unpaid
                                      FROM loan_repayment_schedule WHERE loan_id = ? AND status NOT IN ('PAID', 'WAIVED')) u
                WHERE unpaid <> ROUND(unpaid, 2)""", Integer.class, loan);
    }

    BigDecimal unpaidPrincipal(UUID loan) {
        return jdbc.queryForObject("SELECT SUM(principal_due - principal_paid) FROM loan_repayment_schedule WHERE loan_id = ?",
                BigDecimal.class, loan);
    }

    BigDecimal receivable(UUID loan) {
        return jdbc.queryForObject("SELECT SUM(interest_accrued - interest_paid - interest_waived) FROM loan_repayment_schedule WHERE loan_id = ?",
                BigDecimal.class, loan);
    }

    BigDecimal netDebit(UUID loan, String glCode) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN je.entry_type = 'DEBIT' THEN je.amount ELSE -je.amount END), 0)
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = ?""", BigDecimal.class, loan, glCode);
    }

    BigDecimal rndaDebit(UUID loan, String glCode) {
        return rnda(loan, glCode, "DEBIT");
    }

    BigDecimal rndaCredit(UUID loan, String glCode) {
        return rnda(loan, glCode, "CREDIT");
    }

    BigDecimal rnda(UUID loan, String glCode, String side) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(je.amount), 0) FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = ? AND je.entry_type = ? AND je.reference_number LIKE 'RNDA-%'""",
                BigDecimal.class, loan, glCode, side);
    }

    int roundingJournals(UUID loan) {
        return jdbc.queryForObject("""
                SELECT COUNT(DISTINCT transaction_id) FROM journal_entries WHERE entity_id = ? AND reference_number LIKE 'RNDA-%'""",
                Integer.class, loan);
    }

    int journalCount(UUID loan) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM journal_entries WHERE entity_id = ?", Integer.class, loan);
    }

    String snapshot(UUID loan) {
        return jdbc.queryForList("""
                SELECT installment_no, principal_due, interest_due, interest_accrued, status
                FROM loan_repayment_schedule WHERE loan_id = ? ORDER BY installment_no""", loan).toString();
    }

    static List<String> texts(JsonNode array, String field) {
        List<String> out = new java.util.ArrayList<>();
        array.forEach(n -> out.add(n.get(field).asText()));
        return out;
    }

    JsonNode ok(HttpMethod method, String path) throws Exception {
        ResponseEntity<String> r = send(method, path, null);
        assertThat(r.getStatusCode().is2xxSuccessful()).as(method + " " + path + " " + r.getBody()).isTrue();
        return json.readTree(r.getBody()).get("data");
    }

    String error(HttpMethod method, String path, Object body, int status) throws Exception {
        ResponseEntity<String> r = send(method, path, body);
        assertThat(r.getStatusCode().value()).as(r.getBody()).isEqualTo(status);
        return json.readTree(r.getBody()).get("errors").get(0).get("code").asText();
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
