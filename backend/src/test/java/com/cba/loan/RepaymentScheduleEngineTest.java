package com.cba.loan;


import com.cba.common.time.BankTime;
import com.cba.product.LoanProduct;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

@DisplayName("RepaymentScheduleEngine — annuity EMI calculation")
class RepaymentScheduleEngineTest {

    private RepaymentScheduleEngine engine;

    @BeforeEach
    void setUp() {
        engine = new RepaymentScheduleEngine();
    }

    @Test
    @DisplayName("EMI is correct for a standard personal loan: 10,000 at 14.99% for 24 months")
    void calculateEmi_standardLoan() {
        BigDecimal principal = new BigDecimal("10000.00");
        BigDecimal annualRate = new BigDecimal("14.99");
        int months = 24;

        BigDecimal monthlyRate = annualRate.divide(BigDecimal.valueOf(1200), 20, RoundingMode.HALF_UP);
        BigDecimal emi = engine.calculateEmi(principal, monthlyRate, months);

        // Expected ~484.66 — verified against standard amortization tables
        assertThat(emi).isBetween(new BigDecimal("484.00"), new BigDecimal("486.00"));
    }

    @Test
    @DisplayName("Schedule has exactly termMonths installments")
    void generateSchedule_correctInstallmentCount() {
        Loan loan = loanIn("USD", null);
        List<LoanRepaymentSchedule> schedule = engine.generateAnnuitySchedule(
            loan,
            new BigDecimal("10000.00"),
            new BigDecimal("14.99"),
            24,
            BankTime.today().plusMonths(1)
        );

        assertThat(schedule).hasSize(24);
    }

    @Test
    @DisplayName("Sum of all principal_due equals the original loan principal")
    void generateSchedule_principalSumsToOriginal() {
        Loan loan = loanIn("USD", null);
        BigDecimal principal = new BigDecimal("10000.00");

        List<LoanRepaymentSchedule> schedule = engine.generateAnnuitySchedule(
            loan, principal, new BigDecimal("14.99"), 24,
            BankTime.today().plusMonths(1)
        );

        BigDecimal sumPrincipal = schedule.stream()
            .map(LoanRepaymentSchedule::getPrincipalDue)
            .reduce(BigDecimal.ZERO, BigDecimal::add)
            .setScale(2, RoundingMode.HALF_UP);

        assertThat(sumPrincipal).isEqualByComparingTo(principal);
    }

    @Test
    @DisplayName("First due date is one month from today, subsequent dates increment by month")
    void generateSchedule_dueDatesAreSequential() {
        Loan loan = loanIn("USD", null);
        LocalDate firstDue = LocalDate.of(2024, 6, 5);

        List<LoanRepaymentSchedule> schedule = engine.generateAnnuitySchedule(
            loan, new BigDecimal("5000.00"), new BigDecimal("10.00"), 6, firstDue
        );

        for (int i = 0; i < schedule.size(); i++) {
            assertThat(schedule.get(i).getDueDate()).isEqualTo(firstDue.plusMonths(i));
            assertThat(schedule.get(i).getInstallmentNo()).isEqualTo(i + 1);
        }
    }

    @Test
    @DisplayName("Zero-interest loan splits principal equally across all installments")
    void calculateEmi_zeroInterest() {
        BigDecimal principal = new BigDecimal("6000.00");
        BigDecimal emi = engine.calculateEmi(principal, BigDecimal.ZERO, 6);

        assertThat(emi).isEqualByComparingTo(new BigDecimal("1000"));
    }

    @Test
    @DisplayName("All installments have non-negative interest and principal")
    void generateSchedule_allAmountsPositive() {
        Loan loan = loanIn("USD", null);
        engine.generateAnnuitySchedule(
            loan, new BigDecimal("25000.00"), new BigDecimal("8.50"), 36,
            BankTime.today().plusMonths(1)
        ).forEach(s -> {
            assertThat(s.getPrincipalDue()).isGreaterThanOrEqualTo(BigDecimal.ZERO);
            assertThat(s.getInterestDue()).isGreaterThanOrEqualTo(BigDecimal.ZERO);
            assertThat(s.getTotalDue()).isGreaterThan(BigDecimal.ZERO);
        });
    }

    // ── L.1: every amount a borrower pays is a whole minor unit of the loan's currency ──

    static Loan loanIn(String currency, Integer multiple) {
        LoanProduct product = new LoanProduct();
        product.setCurrencyCode(currency);
        product.setInstallmentAmountInMultiplesOf(multiple);
        Loan loan = new Loan();
        loan.setProduct(product);
        return loan;
    }

    static void assertWhole(List<LoanRepaymentSchedule> schedule, int digits) {
        for (LoanRepaymentSchedule s : schedule) {
            assertThat(s.getPrincipalDue().stripTrailingZeros().scale()).as("principal %s", s.getPrincipalDue()).isLessThanOrEqualTo(digits);
            assertThat(s.getInterestDue().stripTrailingZeros().scale()).as("interest %s", s.getInterestDue()).isLessThanOrEqualTo(digits);
            assertThat(s.getTotalDue().stripTrailingZeros().scale()).as("total %s", s.getTotalDue()).isLessThanOrEqualTo(digits);
            assertThat(s.getTotalDue()).isEqualByComparingTo(s.getPrincipalDue().add(s.getInterestDue()));
        }
    }

    @Test
    @DisplayName("L.1: an NGN schedule is whole kobo — every principal, interest and total — and the principal adds up exactly")
    void wholeKobo() {
        BigDecimal principal = new BigDecimal("1200.00");
        List<LoanRepaymentSchedule> schedule = engine.generateAnnuitySchedule(
                loanIn("NGN", null), principal, new BigDecimal("14.99"), 12, LocalDate.of(2027, 1, 15));
        assertWhole(schedule, 2);
        assertThat(schedule.stream().map(LoanRepaymentSchedule::getPrincipalDue).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(principal); // exactly, not after rounding the sum
        // Every instalment but the last is the same EMI; the last takes the residue.
        BigDecimal emi = schedule.get(0).getTotalDue();
        schedule.subList(0, 11).forEach(s -> assertThat(s.getTotalDue()).isEqualByComparingTo(emi));
        assertThat(emi).isEqualByComparingTo("108.30");
    }

    @Test
    @DisplayName("L.1: a currency with no minor unit (JPY) gets whole yen")
    void wholeYen() {
        List<LoanRepaymentSchedule> schedule = engine.generateAnnuitySchedule(
                loanIn("JPY", null), new BigDecimal("100000"), new BigDecimal("9.5"), 10, LocalDate.of(2027, 1, 15));
        assertWhole(schedule, 0);
        assertThat(schedule.stream().map(LoanRepaymentSchedule::getPrincipalDue).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo("100000");
    }

    @Test
    @DisplayName("L.1: the product's installmentAmountInMultiplesOf rounds the instalment (₦100), the last takes the residue")
    void multipleOf100() {
        BigDecimal principal = new BigDecimal("500000.00");
        List<LoanRepaymentSchedule> schedule = engine.generateAnnuitySchedule(
                loanIn("NGN", 100), principal, new BigDecimal("24"), 12, LocalDate.of(2027, 1, 15));
        assertWhole(schedule, 2);
        schedule.subList(0, 11).forEach(s ->
                assertThat(s.getTotalDue().remainder(new BigDecimal("100"))).isEqualByComparingTo("0"));
        assertThat(schedule.get(0).getTotalDue()).isEqualByComparingTo("47300"); // EMI 47,279.80 → nearest ₦100
        assertThat(schedule.stream().map(LoanRepaymentSchedule::getPrincipalDue).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(principal);
    }

    @Test
    @DisplayName("L.1: a zero-interest loan splits the principal in whole kobo, the remainder on the last instalment")
    void zeroInterestWholeKobo() {
        List<LoanRepaymentSchedule> schedule = engine.generateAnnuitySchedule(
                loanIn("NGN", null), new BigDecimal("1000.00"), BigDecimal.ZERO, 3, LocalDate.of(2027, 1, 15));
        assertWhole(schedule, 2);
        assertThat(schedule.get(0).getTotalDue()).isEqualByComparingTo("333.33");
        assertThat(schedule.get(2).getTotalDue()).isEqualByComparingTo("333.34");
    }

    @Test
    @DisplayName("L.1: rounding is HALF_EVEN (banker's rounding) — a half goes to the even neighbour")
    void halfEven() {
        assertThat(RepaymentScheduleEngine.toMinorUnit(new BigDecimal("0.125"), 2)).isEqualByComparingTo("0.12");
        assertThat(RepaymentScheduleEngine.toMinorUnit(new BigDecimal("0.135"), 2)).isEqualByComparingTo("0.14");
        assertThat(RepaymentScheduleEngine.toMinorUnit(new BigDecimal("2.5"), 0)).isEqualByComparingTo("2");
    }

    @Test
    @DisplayName("L.2 security review: an amount with a huge exponent is refused at once and never printed in plain form")
    void hugeExponentsRefused() {
        assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () -> {
            for (String text : new String[] {"1E-999999999", "1E+999999999", "1E-21", "1E+21"}) {
                BigDecimal amount = new BigDecimal(text);
                assertThat(RepaymentScheduleEngine.isSane(amount)).as(text).isFalse();
                assertThatThrownBy(() -> RepaymentScheduleEngine.requireWhole(amount, "USD", "Charge amount"))
                    .isInstanceOf(com.cba.common.exception.CbaException.class)
                    .hasMessage("Charge amount is not a valid amount");
            }
        });
        assertThat(RepaymentScheduleEngine.isSane(new BigDecimal("12345678901234.5678"))).isTrue();
        assertThatThrownBy(() -> RepaymentScheduleEngine.requireWhole(new BigDecimal("10.005"), "USD", "Charge amount"))
            .hasMessage("Charge amount 10.005 has more decimal places than USD has (2)");
    }
}
