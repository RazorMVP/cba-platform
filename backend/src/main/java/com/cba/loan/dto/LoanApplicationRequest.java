package com.cba.loan.dto;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.UUID;

public record LoanApplicationRequest(
        @NotNull UUID customerId,
        @NotNull UUID productId,
        @NotNull UUID linkedAccountId,

        @NotNull @DecimalMin("1.00")
        BigDecimal principalAmount,

        @NotNull @Min(1)
        Integer termMonths,

        String notes,

        /** Optional (G.1): the group the member borrows through — active, with the borrower an active member. */
        UUID groupId
) {
    public LoanApplicationRequest(UUID customerId, UUID productId, UUID linkedAccountId,
                                  BigDecimal principalAmount, Integer termMonths, String notes) {
        this(customerId, productId, linkedAccountId, principalAmount, termMonths, notes, null);
    }
}
