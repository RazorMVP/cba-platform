package com.cba.product.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * The rate a deposit opening on {@code date} would book (deposit open items R, R2a). {@code source} RATE_CHART: from
 * the chart in force that day; PRODUCT: the product's rate (no chart in force). {@code bandAmount} is the amount the
 * bands were matched on — for a recurring deposit, the instalment times the number of instalments.
 */
public record RateQuoteResponse(
        BigDecimal rate,
        String source,
        UUID rateChartId,
        String rateChartName,
        BigDecimal bandAmount,
        LocalDate date) {}
