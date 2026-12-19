package com.cba.share;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** A share transaction as the API returns it (A.1) — the account by id, not the entity with its customer. */
public record ShareTransactionResponse(
        UUID id,
        UUID shareAccountId,
        ShareAccountTransaction.TransactionType transactionType,
        Long numberOfShares,
        BigDecimal unitPrice,
        BigDecimal totalAmount,
        LocalDate transactionDate) {

    public static ShareTransactionResponse of(ShareAccountTransaction t) {
        return new ShareTransactionResponse(t.getId(), t.getShareAccount().getId(), t.getTransactionType(),
                t.getNumberOfShares(), t.getUnitPrice(), t.getTotalAmount(), t.getTransactionDate());
    }
}
