package com.cba.integration;

import com.cba.common.time.BankTime;
import com.cba.loan.LoanAccrualService;
import com.cba.loan.LoanService;
import com.cba.loan.ScheduleRounding;
import com.cba.loan.dto.LoanApplicationRequest;
import com.cba.loan.dto.LoanRepaymentRequest;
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

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * L.2: the early-payoff (foreclosure) quote and every loan charge are whole minor units, and a percentage charge is
 * the percentage of its base, calculated by the backend. Before L.2 the quote carried the current period's interest
 * at 4 dp (and L.1's sub-unit principal), any charge amount was accepted with any decimals, and a percentage charge
 * was booked at whatever was typed — the web sent the percentage itself as money.
 */
class WholePayoffAndChargesIT extends AbstractIntegrationTest {

    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    static final UUID DEMO_CUSTOMER = UUID.fromString("30000000-0000-0000-0000-000000000001");
    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");
    static final BigDecimal LEGACY = new BigDecimal("0.0043");

    @Autowired TestRestTemplate rest;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired LoanService loanService;
    @Autowired LoanAccrualService loanAccrualService;
    @Autowired ScheduleRounding scheduleRounding;

    @AfterEach
    void systemClock() {
        BankTime.useSystemClock(LAGOS);
    }

    // ── foreclosure ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("mid-period payoff rounding up: the quote is whole, the account pays exactly it, the extra fraction is income, 1101 and 1100 end at zero")
    void payoffRoundedUp() throws Exception {
        UUID loan = disbursed();
        LocalDate date = payoffDate(loan, true);
        JsonNode quote = quoteOn(loan, date);
        assertWhole(quote);
        assertThat(dec(quote, "interest")).isGreaterThan(earned(loan, date));

        foreclose(loan, date, quote);
        assertThat(roundingJournals(loan)).as("nothing to take back").isZero();
    }

    @Test
    @DisplayName("mid-period payoff rounding down: the interest accrued above what is collected is taken back from income (RNDA)")
    void payoffRoundedDown() throws Exception {
        UUID loan = disbursed();
        LocalDate date = payoffDate(loan, false);
        JsonNode quote = quoteOn(loan, date);
        assertWhole(quote);
        BigDecimal shortfall = earned(loan, date).subtract(dec(quote, "interest"));
        assertThat(shortfall.signum()).isPositive();

        foreclose(loan, date, quote);
        assertThat(rnda(loan, "1101", "CREDIT")).isEqualByComparingTo(shortfall);
        assertThat(rnda(loan, "2200", "DEBIT")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a non-performing loan's uncollected fraction comes out of suspense (2200), never into income; suspense ends at zero")
    void nonPerformingPayoff() throws Exception {
        UUID loan = disbursed();
        jdbc.update("UPDATE loans SET non_performing = TRUE, non_performing_since = CURRENT_DATE WHERE id = ?", loan);
        LocalDate date = payoffDate(loan, false);
        JsonNode quote = quoteOn(loan, date);
        assertWhole(quote);
        BigDecimal shortfall = earned(loan, date).subtract(dec(quote, "interest"));

        foreclose(loan, date, quote);
        assertThat(rnda(loan, "2200", "DEBIT")).isEqualByComparingTo(shortfall);
        assertThat(loanColumn(loan, "interest_in_suspense")).isEqualByComparingTo("0");
        assertThat(netDebit(loan, "2200")).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("a loan made whole by L.1 (principal left with 0.0043 by a whole-cent payment) still pays off in a whole amount")
    void legacyLoanPayoff() throws Exception {
        UUID loan = legacyLoanPaidInWholeCents();
        assertThat(loanColumn(loan, "outstanding_balance").stripTrailingZeros().scale())
                .as("the outstanding principal carries a sub-cent fraction").isGreaterThan(2);
        LocalDate firstDue = dueDate(loan, 1);
        LocalDate date = firstDue.plusDays(11);

        JsonNode quote = quoteOn(loan, date);
        assertThat(dec(quote, "total").stripTrailingZeros().scale()).isLessThanOrEqualTo(2);
        assertThat(dec(quote, "principal")).isEqualByComparingTo(loanColumn(loan, "outstanding_balance"));

        foreclose(loan, date, quote);
    }

    // ── charges ──────────────────────────────────────────────────────────────

    @Test
    @DisplayName("a percentage of the loan amount is calculated and rounded to the cent (1.2345% of 1,200 = 14.81)")
    void percentOfAmount() throws Exception {
        UUID loan = disbursed();
        UUID def = definition("PERCENT_OF_AMOUNT", "SPECIFIED_DUE_DATE", new BigDecimal("1.2345"));
        JsonNode charge = addCharge(loan, def, null);
        assertThat(dec(charge, "amount")).isEqualByComparingTo("14.81");
        assertThat(dec(charge, "amountOutstanding")).isEqualByComparingTo("14.81");
    }

    @Test
    @DisplayName("a percentage of interest uses the projected schedule before disbursement and the real one after; amount + interest adds both")
    void percentOfInterest() throws Exception {
        // L.4: all of a loan's lending fees together stay within 2 % of the loan amount (24.00 here, the product's 5.00
        // fee included), so the percentages are small and amount + interest is charged on a second loan.
        UUID approved = approved();
        UUID ofInterest = definition("PERCENT_OF_INTEREST", "SPECIFIED_DUE_DATE", new BigDecimal("5"));
        UUID ofBoth = definition("PERCENT_OF_AMOUNT_AND_INTEREST", "SPECIFIED_DUE_DATE", new BigDecimal("1"));
        BigDecimal before = dec(addCharge(approved, ofInterest, LocalDate.now(LAGOS).plusDays(5)), "amount");
        loanService.disburseLoan(approved);
        BigDecimal interest = jdbc.queryForObject(
                "SELECT SUM(interest_due) FROM loan_repayment_schedule WHERE loan_id = ?", BigDecimal.class, approved);
        BigDecimal expected = interest.multiply(new BigDecimal("5")).movePointLeft(2).setScale(2, RoundingMode.HALF_EVEN);
        assertThat(before).as("projected before disbursement").isEqualByComparingTo(expected);
        assertThat(dec(addCharge(approved, ofInterest, null), "amount")).isEqualByComparingTo(expected);
        UUID second = disbursed();
        BigDecimal interest2 = jdbc.queryForObject(
                "SELECT SUM(interest_due) FROM loan_repayment_schedule WHERE loan_id = ?", BigDecimal.class, second);
        assertThat(dec(addCharge(second, ofBoth, null), "amount")).isEqualByComparingTo(
                new BigDecimal("1200.00").add(interest2).movePointLeft(2).setScale(2, RoundingMode.HALF_EVEN));
    }

    @Test
    @DisplayName("a disbursement percentage charge is calculated and deducted from the proceeds")
    void percentOriginationFee() throws Exception {
        UUID account = account();
        UUID loan = loanService.applyForLoan(new LoanApplicationRequest(
                DEMO_CUSTOMER, USD_LOAN_PRODUCT, account, new BigDecimal("1200.00"), 12, "l2-it")).id();
        loanService.approveLoan(loan, "it");
        UUID def = definition("PERCENT_OF_AMOUNT", "DISBURSEMENT", new BigDecimal("0.5"));   // + the 5.00 product fee ≤ 1 % (L.4)
        assertThat(dec(addCharge(loan, def, null), "amount")).isEqualByComparingTo("6.00");
        BigDecimal productFee = jdbc.queryForObject(
                "SELECT origination_fee FROM loan_products WHERE id = ?", BigDecimal.class, USD_LOAN_PRODUCT);
        BigDecimal balance = accountBalance(account);

        loanService.disburseLoan(loan);

        assertThat(accountBalance(account).subtract(balance))
                .isEqualByComparingTo(new BigDecimal("1200.00").subtract(productFee).subtract(new BigDecimal("6.00")));
    }

    @Test
    @DisplayName("refused: an amount typed for a percentage charge, an amount with more decimals than the currency, a fractional FLAT definition or product fee")
    void refusals() throws Exception {
        UUID loan = disbursed();
        UUID percent = definition("PERCENT_OF_AMOUNT", "SPECIFIED_DUE_DATE", new BigDecimal("1.5"));
        UUID flat = definition("FLAT", "SPECIFIED_DUE_DATE", new BigDecimal("10.00"));
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges",
                body("chargeDefinitionId", percent, "amount", new BigDecimal("1.5")), 400)).isEqualTo("CHARGE_AMOUNT_CALCULATED");
        assertThat(error(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges",
                body("chargeDefinitionId", flat, "amount", new BigDecimal("10.005")), 400)).isEqualTo("INVALID_AMOUNT");
        assertThat(error(HttpMethod.POST, "/api/v1/charges", definitionBody("FLAT", "SPECIFIED_DUE_DATE",
                new BigDecimal("10.005")), 400)).isEqualTo("INVALID_AMOUNT");
        assertThat(error(HttpMethod.POST, "/api/v1/clients/" + DEMO_CUSTOMER + "/charges",
                body("chargeDefinitionId", flat, "amount", new BigDecimal("1.001")), 400)).isEqualTo("INVALID_AMOUNT");
        String tag = UUID.randomUUID().toString().substring(0, 4);
        assertThat(error(HttpMethod.POST, "/api/v1/loan-products", body(
                "name", "L2 loan " + tag, "shortName", "Q" + tag.substring(0, 3), "currencyCode", "USD",
                "minPrincipal", 100, "maxPrincipal", 1000,
                "minInterestRate", 1, "maxInterestRate", 20, "defaultInterestRate", 10,
                "minTermMonths", 1, "maxTermMonths", 12, "originationFee", new BigDecimal("0.005")), 400))
                .isEqualTo("INVALID_AMOUNT");
        // A percentage definition's amount is a percentage: 4 decimal places are fine.
        assertThat(definition("PERCENT_OF_AMOUNT", "SPECIFIED_DUE_DATE", new BigDecimal("1.3456"))).isNotNull();
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    UUID approved() {
        UUID loan = loanService.applyForLoan(new LoanApplicationRequest(
                DEMO_CUSTOMER, USD_LOAN_PRODUCT, account(), new BigDecimal("1200.00"), 12, "l2-it")).id();
        loanService.approveLoan(loan, "it");
        return loan;
    }

    UUID disbursed() {
        UUID loan = approved();
        loanService.disburseLoan(loan);
        return loan;
    }

    /** As L.1's test makes it: 4-dp interest, instalment 1 accrued, paid "in full" in whole cents, then made whole. */
    UUID legacyLoanPaidInWholeCents() {
        UUID loan = disbursed();
        jdbc.update("UPDATE loan_repayment_schedule SET interest_due = interest_due + ?, total_due = total_due + ? WHERE loan_id = ?",
                LEGACY, LEGACY, loan);
        loanAccrualService.runCloseOfBusiness(loan, dueDate(loan, 1));
        BigDecimal total = jdbc.queryForObject(
                "SELECT total_due FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1", BigDecimal.class, loan);
        loanService.makeRepayment(loan, new LoanRepaymentRequest(total.setScale(2, RoundingMode.FLOOR), null, "ACCOUNT", null, null));
        scheduleRounding.run(false);
        return loan;
    }

    /** A day in the first period whose earned interest rounds the way asked (half a cent is avoided). */
    LocalDate payoffDate(UUID loan, boolean up) {
        LocalDate start = jdbc.queryForObject("SELECT disbursement_date FROM loans WHERE id = ?", LocalDate.class, loan);
        LocalDate due = dueDate(loan, 1);
        BigDecimal interest = jdbc.queryForObject(
                "SELECT interest_due FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1", BigDecimal.class, loan);
        for (long d = 1; d < ChronoUnit.DAYS.between(start, due); d++) {
            BigDecimal earned = LoanAccrualService.accruedBy(interest, start, due, start.plusDays(d));
            BigDecimal fraction = earned.subtract(earned.setScale(2, RoundingMode.DOWN));
            int cmp = fraction.compareTo(new BigDecimal("0.005"));
            if (fraction.signum() > 0 && (up ? cmp > 0 : cmp < 0)) return start.plusDays(d);
        }
        throw new IllegalStateException("no day in the period rounds " + (up ? "up" : "down"));
    }

    /** The interest earned in the first period by {@code date}, at 4 dp (what the quote used before L.2). */
    BigDecimal earned(UUID loan, LocalDate date) {
        LocalDate start = jdbc.queryForObject("SELECT disbursement_date FROM loans WHERE id = ?", LocalDate.class, loan);
        BigDecimal interest = jdbc.queryForObject(
                "SELECT interest_due FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1", BigDecimal.class, loan);
        return LoanAccrualService.accruedBy(interest, start, dueDate(loan, 1), date);
    }

    JsonNode quoteOn(UUID loan, LocalDate date) throws Exception {
        BankTime.useClock(Clock.fixed(date.atTime(LocalTime.NOON).atZone(LAGOS).toInstant(), LAGOS));
        return ok(HttpMethod.GET, "/api/v1/loans/" + loan + "/foreclosure-quote", null);
    }

    void assertWhole(JsonNode quote) {
        for (String f : new String[] {"principal", "interest", "fees", "charges", "total"}) {
            assertThat(dec(quote, f).stripTrailingZeros().scale()).as(f + " " + quote.get(f)).isLessThanOrEqualTo(2);
        }
        assertThat(dec(quote, "principal").add(dec(quote, "interest")).add(dec(quote, "fees")).add(dec(quote, "charges")))
                .isEqualByComparingTo(dec(quote, "total"));
    }

    /** Forecloses from the linked account and checks: paid exactly the quote, FORECLOSED, receivables and portfolio at zero, balanced. */
    void foreclose(UUID loan, LocalDate date, JsonNode quote) throws Exception {
        UUID account = jdbc.queryForObject("SELECT linked_account_id FROM loans WHERE id = ?", UUID.class, loan);
        jdbc.update("UPDATE accounts SET balance = 100000 WHERE id = ?", account);
        ok(HttpMethod.POST, "/api/v1/loans/" + loan + "/foreclose",
                body("foreclosureDate", date.toString(), "reason", "L.2 payoff", "paymentMethod", "ACCOUNT"));
        assertThat(accountBalance(account)).as("the account paid exactly the quote")
                .isEqualByComparingTo(new BigDecimal("100000").subtract(dec(quote, "total")));
        assertThat(jdbc.queryForObject("SELECT status FROM loans WHERE id = ?", String.class, loan)).isEqualTo("FORECLOSED");
        assertThat(netDebit(loan, "1100")).isEqualByComparingTo("0");
        assertThat(netDebit(loan, "1101")).isEqualByComparingTo("0");
        assertBalancedPerJournal(loan);
    }

    UUID definition(String calculation, String timeType, BigDecimal amount) throws Exception {
        return UUID.fromString(ok(HttpMethod.POST, "/api/v1/charges", definitionBody(calculation, timeType, amount)).get("id").asText());
    }

    Map<String, Object> definitionBody(String calculation, String timeType, BigDecimal amount) {
        return body("name", "L2 " + calculation + " " + UUID.randomUUID().toString().substring(0, 6), "currencyCode", "USD",
                "chargeAppliesTo", "LOAN", "chargeTimeType", timeType, "chargeCalculation", calculation,
                "amount", amount, "penalty", false, "active", true);
    }

    JsonNode addCharge(UUID loan, UUID def, LocalDate dueDate) throws Exception {
        return ok(HttpMethod.POST, "/api/v1/loans/" + loan + "/charges",
                body("chargeDefinitionId", def, "dueDate", dueDate == null ? null : dueDate.toString()));
    }

    UUID account() {
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 100.00, 'USD', DATE '2025-01-01', 'l2-it')""",
                account, "L2-SAV-" + account.toString().substring(0, 6), DEMO_CUSTOMER, SAVINGS_PRODUCT);
        return account;
    }

    BigDecimal accountBalance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    LocalDate dueDate(UUID loan, int no) {
        return jdbc.queryForObject("SELECT due_date FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = ?",
                LocalDate.class, loan, no);
    }

    BigDecimal loanColumn(UUID loan, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM loans WHERE id = ?", BigDecimal.class, loan);
    }

    BigDecimal netDebit(UUID loan, String glCode) {
        return jdbc.queryForObject("""
                SELECT COALESCE(SUM(CASE WHEN je.entry_type = 'DEBIT' THEN je.amount ELSE -je.amount END), 0)
                FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = ?""", BigDecimal.class, loan, glCode);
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

    void assertBalancedPerJournal(UUID loan) {
        Map<String, BigDecimal> net = new TreeMap<>();
        jdbc.queryForList("SELECT transaction_id, entry_type, amount, currency_code FROM journal_entries WHERE entity_id = ?",
                loan).forEach(row -> net.merge(row.get("transaction_id") + "/" + row.get("currency_code"),
                "DEBIT".equals(row.get("entry_type")) ? (BigDecimal) row.get("amount")
                        : ((BigDecimal) row.get("amount")).negate(), BigDecimal::add));
        net.forEach((k, n) -> assertThat(n).as("net " + k).isEqualByComparingTo("0"));
    }

    static BigDecimal dec(JsonNode node, String field) {
        return node.get(field).decimalValue();
    }

    JsonNode ok(HttpMethod method, String path, Object body) throws Exception {
        ResponseEntity<String> r = send(method, path, body);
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
