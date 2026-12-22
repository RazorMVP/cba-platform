package com.cba.group.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A group's collection sheet for a meeting (restyle 3a-4a): per member loan, what is due by the meeting date and
 * what was collected, each in the loan's currency. Totals are one line per currency — amounts in different
 * currencies are never added.
 */
public record CollectionSheetResponse(
        UUID id,
        UUID groupId,
        LocalDate meetingDate,
        String status,
        List<Item> items,
        List<Total> totals
) {
    @Schema(name = "CollectionSheetItemResponse")
    public record Item(UUID customerId, String customerName, UUID loanId, String loanAccountNumber,
                       String currencyCode, BigDecimal dueAmount, BigDecimal collectedAmount, boolean collected) {}

    @Schema(name = "CollectionSheetTotal")
    public record Total(String currencyCode, BigDecimal due, BigDecimal collected) {}
}
