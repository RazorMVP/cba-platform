package com.cba.deposit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A recurring deposit account as the API returns it (A.1) — ids only, never customer fields (the entity,
 * with its lazy {@code Customer}, was returned until then).
 */
public record RecurringDepositAccountResponse(
        UUID id,
        String accountNumber,
        UUID customerId,
        UUID productId,
        String productName,
        RecurringDepositAccount.Status status,
        String currencyCode,
        BigDecimal mandatoryRecommendedDepositAmount,
        int depositPeriod,
        RecurringDepositProduct.TermType depositPeriodType,
        BigDecimal nominalAnnualInterestRate,
        RecurringDepositAccount.MaturityInstruction maturityInstruction,
        LocalDate expectedFirstDepositOnDate,
        LocalDate submittedOnDate,
        LocalDate approvedOnDate,
        LocalDate rejectedOnDate,
        LocalDate activatedOnDate,
        LocalDate maturityDate,
        BigDecimal maturityAmount,
        LocalDate closedOnDate) {

    /** Call inside a transaction: reads the lazy customer's id and product's name. */
    public static RecurringDepositAccountResponse of(RecurringDepositAccount a) {
        return new RecurringDepositAccountResponse(a.getId(), a.getAccountNumber(), a.getCustomer().getId(),
                a.getProduct().getId(), a.getProduct().getName(), a.getStatus(), a.getCurrencyCode(),
                a.getMandatoryRecommendedDepositAmount(), a.getDepositPeriod(), a.getDepositPeriodType(),
                a.getNominalAnnualInterestRate(), a.getMaturityInstruction(), a.getExpectedFirstDepositOnDate(),
                a.getSubmittedOnDate(), a.getApprovedOnDate(), a.getRejectedOnDate(), a.getActivatedOnDate(),
                a.getMaturityDate(), a.getMaturityAmount(), a.getClosedOnDate());
    }
}
