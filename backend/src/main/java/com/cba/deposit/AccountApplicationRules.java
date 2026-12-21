package com.cba.deposit;

import com.cba.common.exception.CbaException;
import com.cba.customer.Customer;
import com.cba.customer.KycStatus;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * The rules an application for a fixed deposit, recurring deposit or share account must meet, and the
 * lifecycle refusals they share (A.1, decisions D1a and D3a). Since A.2 the fixed/recurring deposit module takes no
 * new applications, so {@link #requireAmountWithin} and {@link #requireTermWithin} wait for GL posting PR 3, which
 * checks a FIXED_DEPOSIT deposit account's amount and term against its product with them (backlog item 25).
 */
public final class AccountApplicationRules {

    private AccountApplicationRules() {}

    /** The same rule as savings accounts and loans. */
    public static void requireKycActive(Customer customer) {
        if (customer.getKycStatus() != KycStatus.ACTIVE) {
            throw CbaException.badRequest("CUSTOMER_NOT_KYC_ACTIVE",
                    "Customer must complete KYC before opening an account");
        }
    }

    public static void requireProductActive(boolean active, String product) {
        if (!active) throw CbaException.badRequest("PRODUCT_INACTIVE", product + " is not active");
    }

    /** {@code amount} must be positive and within [min, max]; a null bound is open. */
    public static void requireAmountWithin(BigDecimal amount, BigDecimal min, BigDecimal max, String field) {
        if (amount == null || amount.signum() <= 0) {
            throw CbaException.badRequest("AMOUNT_OUT_OF_RANGE", field + " must be greater than zero");
        }
        if (min != null && amount.compareTo(min) < 0) {
            throw CbaException.badRequest("AMOUNT_OUT_OF_RANGE", field + " is below the product's minimum of " + min.toPlainString());
        }
        if (max != null && amount.compareTo(max) > 0) {
            throw CbaException.badRequest("AMOUNT_OUT_OF_RANGE", field + " is above the product's maximum of " + max.toPlainString());
        }
    }

    /**
     * The term must be at least the product's minimum and at most its maximum (if any). Terms in different
     * units are compared as the dates they end on from {@code start} — 30 DAYS against 1 MONTH depends on the month.
     * A term type is DAYS, WEEKS, MONTHS or YEARS, which are also {@link ChronoUnit} names.
     */
    public static void requireTermWithin(LocalDate start, int period, Enum<?> type,
                                         int minTerm, Enum<?> minType, Integer maxTerm, Enum<?> maxType) {
        if (period <= 0 || type == null) {
            throw CbaException.badRequest("TERM_OUT_OF_RANGE", "depositPeriod must be greater than zero, with a depositPeriodType");
        }
        LocalDate end = endOf(start, period, type);
        if (minTerm > 0 && end.isBefore(endOf(start, minTerm, minType))) {
            throw CbaException.badRequest("TERM_OUT_OF_RANGE",
                    "The term is shorter than the product's minimum of " + minTerm + " " + minType);
        }
        if (maxTerm != null && maxTerm > 0 && end.isAfter(endOf(start, maxTerm, maxType))) {
            throw CbaException.badRequest("TERM_OUT_OF_RANGE",
                    "The term is longer than the product's maximum of " + maxTerm + " " + maxType);
        }
    }

    public static LocalDate endOf(LocalDate start, int n, Enum<?> type) {
        return start.plus(n, ChronoUnit.valueOf(type.name()));
    }

    /** Approve and reject decide an application, so they need one that is still SUBMITTED. */
    public static void requireSubmitted(Enum<?> status, String account, String command) {
        if (!"SUBMITTED".equals(status.name())) {
            throw CbaException.conflict("INVALID_ACCOUNT_STATE",
                    "Can't " + command + " " + account + ": it is " + status + ", not SUBMITTED");
        }
    }

    /**
     * D1a: commands that move money stay refused until the cash and its journal are built (GL posting PR 3).
     * They used to change a status or a share count with no money behind it — a deposit the ledger doesn't
     * hold (IFRS 9 §3.1.1: the liability exists once the bank is party to the contract and has the funds).
     */
    public static CbaException notBuiltYet(String command, String account) {
        return new CbaException("NOT_BUILT_YET",
                "'" + command + "' on " + account + " moves money, which isn't built yet (the cash and its journal come with GL posting PR 3)",
                HttpStatus.NOT_IMPLEMENTED);
    }

    public static CbaException unknownCommand(String command, String allowed) {
        return CbaException.badRequest("UNKNOWN_COMMAND", "Unknown command: " + command + " (" + allowed + ")");
    }
}
