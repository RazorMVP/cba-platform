package com.cba.charge;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A loan-fee cap rule. {@code inForce}: in force today. {@code editable}: not yet in force, so every field can change;
 * otherwise only {@code effectiveTo}.
 */
public record ChargeCapResponse(
        UUID id,
        RegulatoryCategory category,
        ChargeCap.CurrencyScope currencyScope,
        BigDecimal maxPercent,
        Integer graceDays,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        String source,
        boolean inForce,
        boolean editable) {

    static ChargeCapResponse of(ChargeCap c, LocalDate today) {
        return new ChargeCapResponse(c.getId(), c.getCategory(), c.getCurrencyScope(), c.getMaxPercent(),
                c.getGraceDays(), c.getEffectiveFrom(), c.getEffectiveTo(), c.getSource(), c.inForceOn(today),
                c.getEffectiveFrom().isAfter(today));
    }
}
