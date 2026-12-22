package com.cba.product.dto;

import com.cba.product.*;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

public record DepositProductRequest(

        // ── Core identifiers ─────────────────────────────────────────
        @NotBlank @Size(max = 100)
        String name,

        @NotBlank @Size(max = 4)
        String shortName,

        String description,

        @NotNull
        DepositAccountType accountType,

        @Size(min = 3, max = 3)
        String currencyCode,

        // ── Balance constraints ──────────────────────────────────────
        @DecimalMin("0.00")
        BigDecimal minimumBalance,

        @DecimalMin("0.00")
        BigDecimal minRequiredOpeningBalance,

        // ── Interest configuration ───────────────────────────────────
        @DecimalMin("0.00") @DecimalMax("100.00")
        BigDecimal interestRate,

        InterestCompounding interestCompounding,

        InterestPostingPeriodType interestPostingPeriodType,

        DaysInYearType daysInYearType,

        DaysInMonthType daysInMonthType,

        // ── Lock-in period ───────────────────────────────────────────
        @Min(0)
        Integer lockinPeriodFrequency,

        LockInFrequencyType lockinPeriodFrequencyType,

        // ── Withdrawal settings ──────────────────────────────────────
        Boolean withdrawalFeeForTransfers,

        // ── Overdraft ────────────────────────────────────────────────
        Boolean allowOverdraft,

        @DecimalMin("0.00")
        BigDecimal overdraftLimit,

        @DecimalMin("0.00") @DecimalMax("100.00")
        BigDecimal nominalAnnualInterestRateOverdraft,

        @DecimalMin("0.00")
        BigDecimal minOverdraftForInterestCalculation,

        // ── Accounting ───────────────────────────────────────────────
        AccountingType accountingType,

        // ── GL account linkages ──────────────────────────────────────
        UUID savingsReferenceAccountId,
        UUID savingsControlAccountId,
        UUID transfersInSuspenseAccountId,
        UUID interestOnSavingsAccountId,
        UUID incomeFromFeesAccountId,
        UUID incomeFromPenaltiesAccountId,
        UUID writeOffAccountId,
        UUID overdraftPortfolioControlAccountId,

        // ── Charges ──────────────────────────────────────────────────
        List<UUID> chargeIds,

        // ── Term (FIXED_DEPOSIT products only, PR 3a) ────────────────
        @Min(1) Integer minDepositTerm,
        LockInFrequencyType minDepositTermType,
        @Min(1) Integer maxDepositTerm,
        LockInFrequencyType maxDepositTermType,
        @DecimalMin("0.00") BigDecimal minDepositAmount,
        @DecimalMin("0.00") BigDecimal maxDepositAmount,
        /** Percentage points off the booked rate on pre-closure. */
        @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal preClosureRateReduction,

        // ── Instalments (RECURRING_DEPOSIT products only, PR 3e) ─────
        /** An instalment falls due every recurringFrequency × recurringFrequencyType (DAYS, WEEKS or MONTHS). */
        @Min(1) Integer recurringFrequency,
        LockInFrequencyType recurringFrequencyType,

        // ── Interest payout (FIXED_DEPOSIT products only, deposit open items P1a) ──
        /** What a deposit may choose; AT_MATURITY is always offered. Null = AT_MATURITY only. */
        java.util.List<com.cba.product.InterestPayoutFrequency> allowedInterestPayouts,

        // ── Instalment reminders (RECURRING_DEPOSIT products only, deposit open items N1a) ──
        /** Days before an instalment falls due that the customer is reminded, 1–30; 0 = no reminders;
         *  left out of an update = unchanged. */
        @Min(0) @jakarta.validation.constraints.Max(30) Integer instalmentReminderDays
) {}
