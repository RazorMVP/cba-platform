package com.cba.integration;


import com.cba.common.time.BankTime;
import com.cba.common.DashboardController;
import com.cba.loan.Loan;
import com.cba.loan.LoanAccrualService;
import com.cba.loan.LoanRepository;
import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

/**
 * C.2: the dashboard's money figures with a KES and a USD book side by side.
 *
 * <p>The database is shared with every other IT, so each figure is read before and after this
 * test's own accounts and loans exist and the difference is compared. The bank's currency is set
 * to KES for the test (and put back), so the ordering of the currency lines shows.
 */
@DisplayName("C.2 — dashboard money figures with two currencies on the books")
class DashboardIT extends AbstractIntegrationTest {

    static final UUID KES_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000004");
    static final UUID USD_SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID KES_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000004");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");

    @Autowired DashboardController dashboard;
    @Autowired LoanService loanService;
    @Autowired LoanRepository loanRepository;
    @Autowired TransactionTemplate tx;
    @Autowired JdbcTemplate jdbc;

    static final org.assertj.core.data.Offset<BigDecimal> CENT = within(new BigDecimal("0.01"));

    String savedFunctionalCurrency;

    @BeforeEach
    void bankCurrencyIsShilling() {
        savedFunctionalCurrency = jdbc.queryForObject(
                "SELECT string_value FROM global_configurations WHERE name = 'functional-currency'", String.class);
        jdbc.update("UPDATE global_configurations SET string_value = 'KES' WHERE name = 'functional-currency'");
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("it", null, "ROLE_ADMIN"));
    }

    @AfterEach
    void restore() {
        jdbc.update("UPDATE global_configurations SET string_value = ? WHERE name = 'functional-currency'",
                savedFunctionalCurrency);
        SecurityContextHolder.clearContext();
    }

    /** What this test adds in one currency: a savings account and a loan disbursed into it. */
    record Book(UUID account, UUID loan) {}

    @Test
    @DisplayName("deposit balances and repayment amounts with a KES and a USD book")
    void twoCurrencies() {
        LocalDate today = BankTime.today();
        var kpiBefore = dashboard.getKpis().getBody().data();
        var depositsBefore = dashboard.getDepositAnalytics().getBody().data();
        var repaymentsBefore = dashboard.getRepaymentAnalytics().getBody().data();

        Book kes = book(KES_SAVINGS_PRODUCT, KES_LOAN_PRODUCT, "KES", new BigDecimal("120000.00"));
        Book usd = book(USD_SAVINGS_PRODUCT, USD_LOAN_PRODUCT, "USD", new BigDecimal("1200.00"));
        for (Book b : new Book[]{kes, usd}) {
            // Instalment 1 falls due today with 10.00 paid; instalment 2 fell due on the last day of last
            // month, unpaid — overdue, but not due this month.
            jdbc.update("UPDATE loan_repayment_schedule SET due_date = ?, total_paid = 10, principal_paid = 10, "
                    + "status = 'PARTIALLY_PAID' WHERE loan_id = ? AND installment_no = 1", today, b.loan());
            jdbc.update("UPDATE loan_repayment_schedule SET due_date = ? WHERE loan_id = ? AND installment_no = 2",
                    today.withDayOfMonth(1).minusDays(1), b.loan());
            tx.executeWithoutResult(s -> {
                Loan loan = loanRepository.findById(b.loan()).orElseThrow();
                LoanAccrualService.updateArrears(loan, today);
                loanRepository.save(loan);
            });
        }

        var kpi = dashboard.getKpis().getBody().data();
        var deposits = dashboard.getDepositAnalytics().getBody().data();
        var repayments = dashboard.getRepaymentAnalytics().getBody().data();

        // One line per currency, never a mixed total; the bank's currency (KES here) first.
        assertThat(kpi.depositBalances()).first().extracting(DashboardController.CurrencyBalance::currencyCode)
                .isEqualTo("KES");
        assertThat(kpi.depositBalances().stream().skip(1).map(DashboardController.CurrencyBalance::currencyCode))
                .isSorted();
        assertThat(kpiBalance(kpi, "KES").subtract(kpiBalance(kpiBefore, "KES")))
                .isEqualByComparingTo(balance(kes.account()));
        assertThat(kpiBalance(kpi, "USD").subtract(kpiBalance(kpiBefore, "USD")))
                .isEqualByComparingTo(balance(usd.account()));
        assertThat(kpiAccounts(kpi, "KES") - kpiAccounts(kpiBefore, "KES")).isEqualTo(1);

        assertThat(deposits.balances()).first().extracting(DashboardController.DepositBalances::currencyCode)
                .isEqualTo("KES");
        assertThat(savings(deposits, "KES").subtract(savings(depositsBefore, "KES")))
                .isEqualByComparingTo(balance(kes.account()));
        assertThat(savings(deposits, "USD").subtract(savings(depositsBefore, "USD")))
                .isEqualByComparingTo(balance(usd.account()));
        assertThat(deposits.savingsCount() - depositsBefore.savingsCount()).isEqualTo(2);

        // Repayment amounts per currency, rounded to the currency's digits (KES and USD: 2).
        assertThat(repayments.amounts()).first().extracting(DashboardController.RepaymentAmounts::currencyCode)
                .isEqualTo("KES");
        for (Book b : new Book[]{kes, usd}) {
            String ccy = b == kes ? "KES" : "USD";
            var after = amounts(repayments, ccy);
            var before = amounts(repaymentsBefore, ccy);
            assertThat(after.amountDue().subtract(before.amountDue())).as(ccy + " due")
                    .isCloseTo(totalDue(b.loan(), 1), CENT);
            assertThat(after.amountCollected().subtract(before.amountCollected())).as(ccy + " collected")
                    .isEqualByComparingTo("10.00");
            assertThat(after.overdueBalance().subtract(before.overdueBalance())).as(ccy + " overdue")
                    .isCloseTo(totalDue(b.loan(), 2), CENT);
            assertThat(after.amountDue().scale()).isEqualTo(2);
        }
        assertThat(repayments.overdueInstallmentCount() - repaymentsBefore.overdueInstallmentCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("paying a USD instalment moves the USD collection rate and leaves the KES rate alone")
    void collectionRatePerCurrency() {
        LocalDate today = BankTime.today();
        Book kes = book(KES_SAVINGS_PRODUCT, KES_LOAN_PRODUCT, "KES", new BigDecimal("120000.00"));
        Book usd = book(USD_SAVINGS_PRODUCT, USD_LOAN_PRODUCT, "USD", new BigDecimal("1200.00"));
        for (Book b : new Book[]{kes, usd}) {
            jdbc.update("UPDATE loan_repayment_schedule SET due_date = ? WHERE loan_id = ? AND installment_no = 1",
                    today, b.loan());
        }
        var before = dashboard.getRepaymentAnalytics().getBody().data();

        jdbc.update("UPDATE loan_repayment_schedule SET total_paid = total_due, principal_paid = principal_due, "
                + "interest_paid = interest_due, status = 'PAID' WHERE loan_id = ? AND installment_no = 1", usd.loan());
        var after = dashboard.getRepaymentAnalytics().getBody().data();

        assertThat(amounts(after, "KES").collectionRate()).isEqualTo(amounts(before, "KES").collectionRate());
        assertThat(amounts(after, "USD").collectionRate()).isGreaterThan(amounts(before, "USD").collectionRate());
        var usdAfter = amounts(after, "USD");
        assertThat(BigDecimal.valueOf(usdAfter.collectionRate())).isEqualByComparingTo(
                usdAfter.amountCollected().multiply(BigDecimal.valueOf(100))
                        .divide(usdAfter.amountDue(), 1, java.math.RoundingMode.HALF_UP));
    }

    private static BigDecimal kpiBalance(DashboardController.DashboardKpiResponse k, String ccy) {
        return k.depositBalances().stream().filter(b -> b.currencyCode().equals(ccy))
                .map(DashboardController.CurrencyBalance::amount).findFirst().orElse(BigDecimal.ZERO);
    }

    private static long kpiAccounts(DashboardController.DashboardKpiResponse k, String ccy) {
        return k.depositBalances().stream().filter(b -> b.currencyCode().equals(ccy))
                .mapToLong(DashboardController.CurrencyBalance::accounts).findFirst().orElse(0);
    }

    private static BigDecimal savings(DashboardController.DepositAnalyticsResponse d, String ccy) {
        return d.balances().stream().filter(b -> b.currencyCode().equals(ccy))
                .map(DashboardController.DepositBalances::savings).findFirst().orElse(BigDecimal.ZERO);
    }

    private static DashboardController.RepaymentAmounts amounts(
            DashboardController.RepaymentAnalyticsResponse r, String ccy) {
        return r.amounts().stream().filter(a -> a.currencyCode().equals(ccy)).findFirst()
                .orElse(new DashboardController.RepaymentAmounts(ccy, BigDecimal.ZERO, BigDecimal.ZERO, 0,
                        BigDecimal.ZERO));
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    private Book book(UUID savingsProduct, UUID loanProduct, String currency, BigDecimal principal) {
        UUID customer = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO customers (id, external_id, first_name_encrypted, last_name_encrypted,
                                       email_encrypted, phone_encrypted, date_of_birth, kyc_status, created_by)
                VALUES (?, ?, 'DEMO_ENC:Dash', 'DEMO_ENC:Board', 'DEMO_ENC:c2@example.com',
                        'DEMO_ENC:+234 000 000 0002', DATE '1990-01-01', 'ACTIVE', 'c2-it')""",
                customer, "C2-" + customer.toString().substring(0, 8));
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 1000.00, ?, DATE '2025-01-01', 'c2-it')""",
                account, "C2-" + account.toString().substring(0, 8), customer, savingsProduct, currency);
        UUID loan = loanService.applyForLoan(new LoanApplicationRequest(
                customer, loanProduct, account, principal, 12, "c2-it")).id();
        loanService.approveLoan(loan, "it");
        loanService.disburseLoan(loan);
        return new Book(account, loan);
    }

    private BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    private BigDecimal totalDue(UUID loan, int installment) {
        return jdbc.queryForObject(
                "SELECT total_due FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = ?",
                BigDecimal.class, loan, installment);
    }
}
