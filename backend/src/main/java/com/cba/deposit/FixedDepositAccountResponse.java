package com.cba.deposit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A fixed deposit account as the API returns it (A.1). The entity was returned until then, with its lazy
 * {@code Customer}: a Hibernate proxy Jackson can't write, or — with the session open — the customer's
 * decrypted name, email, phone and national ID. Only ids, never customer fields.
 */
public record FixedDepositAccountResponse(
        UUID id,
        String accountNumber,
        UUID customerId,
        UUID productId,
        String productName,
        FixedDepositAccount.Status status,
        String currencyCode,
        BigDecimal depositAmount,
        int depositPeriod,
        FixedDepositProduct.TermType depositPeriodType,
        BigDecimal nominalAnnualInterestRate,
        FixedDepositAccount.MaturityInstruction maturityInstruction,
        LocalDate expectedFirstDepositOnDate,
        LocalDate submittedOnDate,
        LocalDate approvedOnDate,
        LocalDate rejectedOnDate,
        LocalDate activatedOnDate,
        LocalDate maturityDate,
        BigDecimal maturityAmount,
        LocalDate closedOnDate) {

    /** Call inside a transaction: reads the lazy customer's id and product's name. */
    public static FixedDepositAccountResponse of(FixedDepositAccount a) {
        return new FixedDepositAccountResponse(a.getId(), a.getAccountNumber(), a.getCustomer().getId(),
                a.getProduct().getId(), a.getProduct().getName(), a.getStatus(), a.getCurrencyCode(),
                a.getDepositAmount(), a.getDepositPeriod(), a.getDepositPeriodType(),
                a.getNominalAnnualInterestRate(), a.getMaturityInstruction(), a.getExpectedFirstDepositOnDate(),
                a.getSubmittedOnDate(), a.getApprovedOnDate(), a.getRejectedOnDate(), a.getActivatedOnDate(),
                a.getMaturityDate(), a.getMaturityAmount(), a.getClosedOnDate());
    }
}
