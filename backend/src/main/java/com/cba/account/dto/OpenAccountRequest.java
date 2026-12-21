package com.cba.account.dto;

import com.cba.account.AccountType;
import com.cba.account.term.DepositAccountTerm;
import com.cba.product.LockInFrequencyType;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Opens a deposit account. A FIXED_DEPOSIT account is a term deposit (PR 3a): it also needs {@code depositAmount},
 * {@code depositPeriod} + {@code depositPeriodType} within the product's ranges and a {@code maturityInstruction}
 * ({@code maturityTargetAccountId} for TRANSFER_TO_SAVINGS). A RECURRING_DEPOSIT account (PR 3e) needs
 * {@code instalmentAmount} within the product's instalment range instead of {@code depositAmount}, the same term
 * fields, and HOLD or TRANSFER_TO_SAVINGS. The other fields are ignored for other account types.
 */
public record OpenAccountRequest(
        @NotNull(message = "Customer ID is required")
        UUID customerId,

        @NotNull(message = "Product ID is required")
        UUID productId,

        @NotNull(message = "Account type is required")
        AccountType accountType,

        String currencyCode,

        BigDecimal depositAmount,
        Integer depositPeriod,
        LockInFrequencyType depositPeriodType,
        DepositAccountTerm.MaturityInstruction maturityInstruction,
        UUID maturityTargetAccountId,
        /** RECURRING_DEPOSIT only: the amount due each period (PR 3e). */
        BigDecimal instalmentAmount,
        /** FIXED_DEPOSIT only: when interest is paid (deposit open items P1a); null = AT_MATURITY. */
        com.cba.product.InterestPayoutFrequency interestPayout,
        /** Where MONTHLY / QUARTERLY payouts go: another account of the customer, same currency. */
        UUID interestPayoutAccountId
) {
    /** A savings, checking or (legacy) account without a term. */
    public OpenAccountRequest(UUID customerId, UUID productId, AccountType accountType, String currencyCode) {
        this(customerId, productId, accountType, currencyCode, null, null, null, null, null, null, null, null);
    }

    /** A fixed (term) deposit (PR 3a). */
    public OpenAccountRequest(UUID customerId, UUID productId, AccountType accountType, String currencyCode,
                              BigDecimal depositAmount, Integer depositPeriod, LockInFrequencyType depositPeriodType,
                              DepositAccountTerm.MaturityInstruction maturityInstruction, UUID maturityTargetAccountId) {
        this(customerId, productId, accountType, currencyCode, depositAmount, depositPeriod, depositPeriodType,
                maturityInstruction, maturityTargetAccountId, null, null, null);
    }
}
