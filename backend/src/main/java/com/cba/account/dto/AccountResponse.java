package com.cba.account.dto;

import com.cba.account.AccountStatus;
import com.cba.account.AccountType;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record AccountResponse(
        UUID id,
        String accountNumber,
        UUID customerId,
        String customerName,
        String productName,
        AccountType accountType,
        AccountStatus status,
        BigDecimal balance,
        /** balance minus sum of all active holds — the amount the account holder can actually spend. */
        BigDecimal availableBalance,
        /** sum of all active holds on this account. */
        BigDecimal onHoldAmount,
        String currencyCode,
        LocalDate openedDate,
        LocalDate closedDate,
        LocalDate lastTransactionDate,
        Instant createdAt,
        /** true when the linked deposit product allows overdraft spending below zero. */
        boolean allowOverdraft,
        /** maximum negative balance allowed; null when allowOverdraft is false. */
        BigDecimal overdraftLimit,
        /** minimum balance the account must maintain; enforced on every debit. */
        BigDecimal minimumBalance,
        /**
         * Date on which the lock-in period expires (null when the product has no lock-in).
         * Withdrawals are blocked before this date when the enforce-lockin-period-withdrawal
         * global config flag is enabled.
         */
        LocalDate lockinExpiryDate,
        /** The term of a term deposit (PR 3a); null for every other account. */
        Term term,
        /** Savings interest owed and when it is next credited (deposit open items W1a); null for a term deposit. */
        SavingsInterest savingsInterest
) {
    /**
     * Savings interest accrued nightly and not yet credited: credited to the balance, net of withholding tax, at the end
     * of the product's posting period ({@code nextPostingDate}), or on {@code ?command=postInterest}.
     */
    public record SavingsInterest(
            BigDecimal interestAccrued,
            LocalDate interestAccruedThrough,
            String postingPeriod,
            LocalDate nextPostingDate
    ) {}

    /**
     * A term deposit's current term. {@code interestAccrued} is owed, not yet paid: it is credited to the balance at
     * maturity, net of withholding tax (3b). Dates are null until the deposit is activated (funded).
     */
    public record Term(
            String status,
            BigDecimal principal,
            BigDecimal bookedRate,
            int depositPeriod,
            String depositPeriodType,
            LocalDate startDate,
            LocalDate maturityDate,
            String maturityInstruction,
            java.util.UUID maturityTargetAccountId,
            BigDecimal interestAccrued,
            LocalDate interestAccruedThrough,
            int renewalCount,
            /** When the term ended (maturity or pre-closure); null while it runs. */
            LocalDate closedOn,
            /** The rate the interest was paid at: booked at maturity, the penal rate on pre-closure. */
            BigDecimal paidRate,
            // ── Recurring deposits (PR 3e); null for a fixed deposit ──
            /** The amount due each period; {@code principal} is what has been paid in so far. */
            BigDecimal instalmentAmount,
            Integer recurringFrequency,
            String recurringFrequencyType,
            Integer instalmentsTotal,
            Integer instalmentsPaid,
            /** Due dates passed without the instalment fully paid (derived on every read, never stored). */
            Integer instalmentsMissed,
            BigDecimal amountOverdue,
            /** The first instalment due today or later that isn't fully paid. */
            LocalDate nextDueDate,
            BigDecimal totalPaidIn,
            // ── Interest payout (deposit open items P1a) ──
            /** AT_MATURITY, MONTHLY or QUARTERLY. */
            String interestPayout,
            java.util.UUID interestPayoutAccountId,
            /** Gross interest paid out so far; {@code interestAccrued − interestPaid} is still owed. */
            BigDecimal interestPaid,
            /** The last payout date handled; null before the first. */
            LocalDate interestPaidThrough,
            /** The next payout date, or null when the rest is paid at maturity. */
            LocalDate nextInterestPayoutDate,
            /** The rate chart {@code bookedRate} came from; null when it is the product's rate (open items R). */
            java.util.UUID rateChartId) {}
}
