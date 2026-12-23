package com.cba.group.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A group's collection sheet for a meeting (restyle 3a-4a): per member loan, what is due by the meeting date and
 * what was collected, each in the loan's currency. Totals are one line per currency — amounts in different
 * currencies are never added. Once saved (G1b): PROCESSED, when and by whom, the till its cash went into, and per
 * line how it was paid and the repayment's journal transaction.
 */
public record CollectionSheetResponse(
        UUID id,
        UUID groupId,
        LocalDate meetingDate,
        String status,
        List<Item> items,
        List<Total> totals,
        Instant processedAt,
        String processedBy,
        UUID tellerSessionId
) {
    @Schema(name = "CollectionSheetItemResponse")
    public record Item(UUID customerId, String customerName, UUID loanId, String loanAccountNumber,
                       String currencyCode, BigDecimal dueAmount, BigDecimal collectedAmount, boolean collected,
                       String paymentMethod, UUID sourceAccountId, String journalTransactionId) {}

    @Schema(name = "CollectionSheetTotal")
    public record Total(String currencyCode, BigDecimal due, BigDecimal collected) {}
}
