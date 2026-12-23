package com.cba.integration;

import com.cba.charge.ChargeDefinition;
import com.cba.charge.ChargeService;
import com.cba.charge.LoanCharge;
import com.cba.common.time.BankTime;
import com.cba.loan.Loan;
import com.cba.loan.LoanAccrualService;
import com.cba.loan.LoanRepaymentSchedule;
import com.cba.loan.LoanRepository;
import com.cba.loan.LoanService;
import com.cba.loan.dto.LoanApplicationRequest;
import com.cba.loan.dto.LoanRepaymentRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.support.TransactionTemplate;

import jakarta.persistence.EntityManager;
import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * L.3: on one loan, money and schedule changes happen one at a time. Every path that moves money on a loan or writes
 * its schedule takes the loan row lock first ({@code SELECT … FOR UPDATE}); the schedule rows carry a version as a
 * backstop. Before L.3 a repayment that paid only interest or fees changed no {@code loans} column, so the loan's own
 * version didn't see it: two at once were both debited and journalled while the schedule kept one.
 */
class LoanConcurrencyIT extends AbstractIntegrationTest {

    static final ZoneId LAGOS = ZoneId.of("Africa/Lagos");
    static final UUID DEMO_CUSTOMER = UUID.fromString("30000000-0000-0000-0000-000000000001");
    static final UUID SAVINGS_PRODUCT = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID USD_LOAN_PRODUCT = UUID.fromString("20000000-0000-0000-0000-000000000001");
    static final BigDecimal TWO = new BigDecimal("2.00");

    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired LoanService loanService;
    @Autowired LoanAccrualService loanAccrualService;
    @Autowired LoanRepository loanRepository;
    @Autowired ChargeService chargeService;
    @Autowired TransactionTemplate tx;
    @Autowired EntityManager entityManager;

    final ExecutorService pool = Executors.newFixedThreadPool(2);

    @AfterEach
    void cleanUp() {
        pool.shutdownNow();
        BankTime.useSystemClock(LAGOS);
    }

    @Test
    @DisplayName("an interest-only repayment waits for the loan's row lock")
    void repaymentWaitsForTheLoanLock() throws Exception {
        UUID loan = loanWithInterestDue();
        assertWaitsForLock(loan, () -> loanService.makeRepayment(loan, interestOnly()));
    }

    @Test
    @DisplayName("two interest-only repayments at once both count: the schedule, GL 1101 and the account agree")
    void twoRepaymentsBothCount() throws Exception {
        UUID loan = loanWithInterestDue();
        UUID account = jdbc.queryForObject("SELECT linked_account_id FROM loans WHERE id = ?", UUID.class, loan);
        BigDecimal balance = balance(account);
        BigDecimal paidBefore = interestPaid(loan);
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Object>> both = List.of(1, 2).stream().map(n -> CompletableFuture.supplyAsync(() -> {
            await(start);
            return (Object) loanService.makeRepayment(loan, interestOnly());
        }, pool)).toList();
        start.countDown();
        for (CompletableFuture<Object> f : both) f.get(30, TimeUnit.SECONDS);

        assertThat(balance.subtract(balance(account))).as("the account paid twice").isEqualByComparingTo("4.00");
        assertThat(interestPaid(loan).subtract(paidBefore)).as("the schedule shows both").isEqualByComparingTo("4.00");
        assertThat(jdbc.queryForObject("""
                SELECT COALESCE(SUM(je.amount), 0) FROM journal_entries je JOIN gl_accounts g ON g.id = je.gl_account_id
                WHERE je.entity_id = ? AND g.gl_code = '1101' AND je.entry_type = 'CREDIT' AND je.reference_number LIKE 'RPMT-%'""",
                BigDecimal.class, loan)).as("interest receivable credited by both").isEqualByComparingTo("4.00");
    }

    @Test
    @DisplayName("the nightly accrual and a charge payment wait for the loan's row lock too")
    void accrualAndChargePaymentWait() throws Exception {
        UUID loan = loanWithInterestDue();
        LocalDate later = jdbc.queryForObject(
                "SELECT due_date FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 2", LocalDate.class, loan);
        assertWaitsForLock(loan, () -> { loanAccrualService.runCloseOfBusiness(loan, later); return null; });

        ChargeDefinition fee = chargeService.createCharge(new ChargeService.CreateChargeRequest(
                "L3 fee " + UUID.randomUUID().toString().substring(0, 6), "USD",
                ChargeDefinition.ChargeAppliesTo.LOAN, ChargeDefinition.ChargeTimeType.OVERDUE_INSTALLMENT,
                ChargeDefinition.ChargeCalculation.FLAT, new BigDecimal("5.00"), true, true));
        LoanCharge charge = chargeService.addLoanCharge(loan, new ChargeService.AddChargeRequest(fee.getId(), null, null));
        assertWaitsForLock(loan, () -> chargeService.payLoanCharge(loan, charge.getId(), null));
    }

    @Test
    @DisplayName("a schedule row changed by another writer is never overwritten: the flush fails on its version")
    void staleScheduleRowRefused() {
        UUID loan = loanWithInterestDue();
        UUID row = jdbc.queryForObject(
                "SELECT id FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1", UUID.class, loan);
        assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
            Loan l = loanRepository.findById(loan).orElseThrow();
            LoanRepaymentSchedule first = l.getRepaymentSchedule().stream()
                    .filter(i -> i.getId().equals(row)).findFirst().orElseThrow();
            first.setInterestPaid(first.getInterestPaid().add(new BigDecimal("0.01")));
            // Another writer commits a change to the same row in between.
            jdbc.update("UPDATE loan_repayment_schedule SET version = version + 1 WHERE id = ?", row);
            entityManager.flush();
        })).isInstanceOfAny(jakarta.persistence.OptimisticLockException.class, ObjectOptimisticLockingFailureException.class);
    }

    // ── helpers ──────────────────────────────────────────────────────────────

    interface Action { Object run() throws Exception; }

    /**
     * Holds the loan's row lock from another connection, starts {@code action}, and checks it is still waiting after
     * a second and finishes once the lock is released.
     */
    void assertWaitsForLock(UUID loan, Action action) throws Exception {
        try (Connection con = dataSource.getConnection()) {
            con.setAutoCommit(false);
            try (PreparedStatement ps = con.prepareStatement("SELECT id FROM loans WHERE id = ? FOR UPDATE")) {
                ps.setObject(1, loan);
                ps.executeQuery();
            }
            CompletableFuture<Object> running = CompletableFuture.supplyAsync(() -> {
                try {
                    return action.run();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }, pool);
            Thread.sleep(1_000);
            assertThat(running).as("waits while another writer holds the loan").isNotDone();
            con.commit();
            running.get(30, TimeUnit.SECONDS);
        }
    }

    /** A disbursed loan with instalment 1 due and fully accrued, nothing paid; today = its due date. */
    UUID loanWithInterestDue() {
        UUID account = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO accounts (id, account_number, customer_id, product_id, account_type,
                                      status, balance, currency_code, opened_date, created_by)
                VALUES (?, ?, ?, ?, 'SAVINGS', 'ACTIVE', 1000.00, 'USD', DATE '2025-01-01', 'l3-it')""",
                account, "L3-SAV-" + account.toString().substring(0, 6), DEMO_CUSTOMER, SAVINGS_PRODUCT);
        UUID loan = loanService.applyForLoan(new LoanApplicationRequest(
                DEMO_CUSTOMER, USD_LOAN_PRODUCT, account, new BigDecimal("1200.00"), 12, "l3-it")).id();
        loanService.approveLoan(loan, "it");
        loanService.disburseLoan(loan);
        LocalDate due = jdbc.queryForObject(
                "SELECT due_date FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1", LocalDate.class, loan);
        loanAccrualService.runCloseOfBusiness(loan, due);
        BankTime.useClock(Clock.fixed(due.atTime(LocalTime.NOON).atZone(LAGOS).toInstant(), LAGOS));
        assertThat(jdbc.queryForObject(
                "SELECT interest_due FROM loan_repayment_schedule WHERE loan_id = ? AND installment_no = 1", BigDecimal.class, loan))
                .as("two payments of 2.00 stay within instalment 1's interest").isGreaterThan(new BigDecimal("4.00"));
        return loan;
    }

    static LoanRepaymentRequest interestOnly() {
        return new LoanRepaymentRequest(TWO, null, "ACCOUNT", null, null);
    }

    BigDecimal balance(UUID account) {
        return jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", BigDecimal.class, account);
    }

    BigDecimal interestPaid(UUID loan) {
        return jdbc.queryForObject("SELECT SUM(interest_paid) FROM loan_repayment_schedule WHERE loan_id = ?", BigDecimal.class, loan);
    }

    static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
