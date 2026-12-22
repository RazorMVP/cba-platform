package com.cba.group.dto;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One member's share of a group loan (GLIM, restyle 3a-4a): the loan, the member and their individual amount in the
 * loan's currency. The web groups the rows by loan.
 */
public record GlimAccountResponse(
        UUID id,
        UUID loanId,
        String loanAccountNumber,
        String loanStatus,
        UUID customerId,
        String customerName,
        BigDecimal individualAmount,
        String currencyCode
) {}
