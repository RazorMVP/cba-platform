package com.cba.group.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Saving a collection sheet (G.1 G1b): one line per loan on the sheet, each exactly once. A line is what that
 * member paid at the meeting — 0 when nothing was paid — and how: CASH into {@code tellerSessionId} (the saver's
 * own open till, in the loan's currency) or ACCOUNT from the borrower's own account ({@code sourceAccountId}, the
 * loan's linked account when left out). Every line is checked before anything is posted, and the whole sheet is
 * saved or none of it.
 */
public record CollectionSheetSaveRequest(
        UUID tellerSessionId,
        @NotNull List<Line> lines
) {
    @Schema(name = "CollectionSheetSaveLine")
    public record Line(UUID loanId, BigDecimal amount, String paymentMethod, UUID sourceAccountId) {}
}
