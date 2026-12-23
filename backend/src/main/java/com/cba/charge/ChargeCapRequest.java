package com.cba.charge;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * A loan-fee cap rule (L.4). {@code maxPercent} is a per cent of the category's base — for {@code PENAL_CHARGE} per
 * month of the unpaid amount; {@code graceDays} is for {@code PENAL_CHARGE} only (left out = 0).
 */
public record ChargeCapRequest(
        @NotNull RegulatoryCategory category,
        @NotNull ChargeCap.CurrencyScope currencyScope,
        @NotNull @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 4) BigDecimal maxPercent,
        @Min(0) @Max(365) Integer graceDays,
        @NotNull LocalDate effectiveFrom,
        LocalDate effectiveTo,
        @NotBlank @Size(max = 200) String source) {}
