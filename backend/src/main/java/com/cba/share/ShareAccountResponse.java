package com.cba.share;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A share account as the API returns it (A.1) — ids only, never customer fields (the entity, with its
 * lazy {@code Customer}, was returned until then).
 */
public record ShareAccountResponse(
        UUID id,
        String accountNumber,
        UUID customerId,
        UUID productId,
        String productName,
        ShareAccount.Status status,
        String currencyCode,
        Long requestedShares,
        Long approvedShares,
        Long totalSharesHeld,
        BigDecimal unitPrice,
        LocalDate submittedOnDate,
        LocalDate approvedOnDate,
        LocalDate rejectedOnDate,
        LocalDate activatedOnDate,
        LocalDate closedOnDate) {

    /** Call inside a transaction: reads the lazy customer's id and product's name. */
    public static ShareAccountResponse of(ShareAccount a) {
        return new ShareAccountResponse(a.getId(), a.getAccountNumber(), a.getCustomer().getId(),
                a.getProduct().getId(), a.getProduct().getName(), a.getStatus(), a.getCurrencyCode(),
                a.getRequestedShares(), a.getApprovedShares(), a.getTotalSharesHeld(), a.getUnitPrice(),
                a.getSubmittedOnDate(), a.getApprovedOnDate(), a.getRejectedOnDate(), a.getActivatedOnDate(),
                a.getClosedOnDate());
    }
}
