package com.cba.loan;

import com.cba.common.exception.CbaException;
import com.cba.common.money.CurrencyCodes;
import com.cba.product.LoanProduct;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;

/**
 * Generates amortization schedules for loan products.
 * Supports ANNUITY (equal installments / EMI) — the CBA default.
 *
 * EMI formula: P × r × (1+r)^n / ((1+r)^n − 1)
 * where r = monthly rate = annualRate / 1200 (rate stored as percentage, e.g. 14.99)
 *
 * <p>L.1: every amount a borrower pays is a whole minor unit of the loan's currency (kobo, cents; yen have none).
 * The EMI is rounded HALF_EVEN to the product's {@code installmentAmountInMultiplesOf} when set, else to the minor
 * unit; each period's interest is rounded HALF_EVEN to the minor unit; principal = EMI − interest; the last
 * instalment takes the principal left. Until L.1 every amount was kept to 4 decimal places, which no cash or account
 * payment could settle exactly. Fineract's rule; HALF_EVEN is its default rounding mode.
 */
@Component
public class RepaymentScheduleEngine {

    static final RoundingMode ROUNDING = RoundingMode.HALF_EVEN;
    private static final MathContext MC = new MathContext(20, RoundingMode.HALF_UP);

    /** A schedule in the currency of the loan's product, rounded to its minor unit and instalment multiple. */
    public List<LoanRepaymentSchedule> generateAnnuitySchedule(
            Loan loan, BigDecimal principal, BigDecimal annualRatePercent,
            int termMonths, LocalDate firstDueDate) {
        LoanProduct product = loan.getProduct();
        if (product == null) throw new IllegalStateException("A loan's schedule needs its product (for the currency)");
        return generateAnnuitySchedule(loan, principal, annualRatePercent, termMonths, firstDueDate,
                minorDigits(product.getCurrencyCode()), product.getInstallmentAmountInMultiplesOf());
    }

    List<LoanRepaymentSchedule> generateAnnuitySchedule(
            Loan loan, BigDecimal principal, BigDecimal annualRatePercent,
            int termMonths, LocalDate firstDueDate, int digits, Integer multipleOf) {

        // Monthly rate: annualRate% / 1200
        BigDecimal r = annualRatePercent.divide(BigDecimal.valueOf(1200), MC);
        BigDecimal emi = instalment(calculateEmi(principal, r, termMonths), digits, multipleOf);

        List<LoanRepaymentSchedule> schedule = new ArrayList<>(termMonths);
        BigDecimal outstandingPrincipal = principal;

        for (int i = 1; i <= termMonths; i++) {
            BigDecimal interestDue = toMinorUnit(outstandingPrincipal.multiply(r, MC), digits);

            BigDecimal principalDue;
            if (i == termMonths) {
                // Last instalment: the principal left, so the schedule repays exactly what was lent.
                principalDue = outstandingPrincipal;
            } else {
                // Never negative (an EMI rounded down to a large multiple) and never more than is left.
                principalDue = emi.subtract(interestDue).max(BigDecimal.ZERO).min(outstandingPrincipal);
            }

            LoanRepaymentSchedule installment = new LoanRepaymentSchedule();
            installment.setLoan(loan);
            installment.setInstallmentNo(i);
            installment.setDueDate(firstDueDate.plusMonths(i - 1L));
            installment.setPrincipalDue(principalDue);
            installment.setInterestDue(interestDue);
            installment.setFeesDue(BigDecimal.ZERO);
            installment.setTotalDue(principalDue.add(interestDue));

            schedule.add(installment);
            outstandingPrincipal = outstandingPrincipal.subtract(principalDue);
        }

        return schedule;
    }

    /**
     * EMI = P × r × (1+r)^n / ((1+r)^n − 1), unrounded (the schedule rounds it to the instalment unit).
     */
    BigDecimal calculateEmi(BigDecimal principal, BigDecimal monthlyRate, int termMonths) {
        if (monthlyRate.compareTo(BigDecimal.ZERO) == 0) {
            // Zero-interest loan: equal principal splits
            return principal.divide(BigDecimal.valueOf(termMonths), MC);
        }
        BigDecimal onePlusR = BigDecimal.ONE.add(monthlyRate, MC);
        BigDecimal onePlusRpowN = onePlusR.pow(termMonths, MC);
        BigDecimal numerator = principal.multiply(monthlyRate, MC).multiply(onePlusRpowN, MC);
        BigDecimal denominator = onePlusRpowN.subtract(BigDecimal.ONE, MC);
        return numerator.divide(denominator, MC);
    }

    /** The EMI rounded to the product's multiple (major units, e.g. 100 = ₦100), never below one minor unit. */
    static BigDecimal instalment(BigDecimal emi, int digits, Integer multipleOf) {
        if (multipleOf != null && multipleOf > 1) {
            BigDecimal m = BigDecimal.valueOf(multipleOf);
            BigDecimal rounded = emi.divide(m, 0, ROUNDING).multiply(m);
            if (rounded.signum() > 0) return rounded.setScale(digits, ROUNDING);
        }
        return toMinorUnit(emi, digits);
    }

    /** {@code amount} rounded HALF_EVEN to the currency's minor unit. */
    public static BigDecimal toMinorUnit(BigDecimal amount, int digits) {
        return amount.setScale(digits, ROUNDING);
    }

    /** The currency's minor-unit digits: NGN 2, JPY 0, KWD 3. */
    public static int minorDigits(String currencyCode) {
        Currency currency = CurrencyCodes.parse(currencyCode).orElseThrow(() -> CbaException.badRequest(
                "INVALID_CURRENCY", "The loan's currency " + currencyCode + " is not an ISO 4217 code"));
        return Math.max(currency.getDefaultFractionDigits(), 0);
    }

    /** True when {@code amount} has no more decimal places than the currency's minor unit. */
    public static boolean isWhole(BigDecimal amount, int digits) {
        return amount.stripTrailingZeros().scale() <= digits;
    }

    /**
     * L.1/L.2: money that changes hands is a whole minor unit of its currency (kobo, cents) — a payment, a charge, a
     * fee, the amount lent. A fraction can't be paid in cash or from an account. {@code 400 INVALID_AMOUNT} otherwise;
     * a null amount is left to the caller.
     */
    public static void requireWhole(BigDecimal amount, String currencyCode, String what) {
        if (amount == null) return;
        requireSane(amount, what);
        int digits = minorDigits(currencyCode);
        if (!isWhole(amount, digits)) {
            throw CbaException.badRequest("INVALID_AMOUNT", what + " " + amount.stripTrailingZeros()
                    + " has more decimal places than " + currencyCode + " has (" + digits + ")");
        }
    }

    /**
     * A number a person could have meant: at most 30 significant digits and an exponent within ±20. JSON accepts
     * {@code 1e-999999999} in 12 characters; printed in plain form, or rounded to a currency's digits, its exponent is
     * expanded into a billion digits (commit security review, L.2). The value is never echoed.
     */
    public static boolean isSane(BigDecimal amount) {
        return amount == null || (Math.abs((long) amount.scale()) <= 20 && amount.precision() <= 30);
    }

    /** {@code 400 INVALID_AMOUNT} for a number outside {@link #isSane}. */
    public static void requireSane(BigDecimal amount, String what) {
        if (!isSane(amount)) {
            throw CbaException.badRequest("INVALID_AMOUNT", what + " is not a valid amount");
        }
    }
}
