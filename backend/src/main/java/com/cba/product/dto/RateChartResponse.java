package com.cba.product.dto;

import com.cba.product.DepositRateChart;
import com.cba.product.DepositRateSlab;
import com.cba.product.LockInFrequencyType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A rate chart (deposit open items R). {@code inUse}: a deposit booked its rate from it, so it can't be deleted and
 * only its name and end date can change.
 */
public record RateChartResponse(
        UUID id,
        UUID productId,
        String name,
        LockInFrequencyType termType,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        boolean inUse,
        List<Slab> slabs) {

    @Schema(name = "RateChartSlab")
    public record Slab(int termOver, Integer termUpTo, BigDecimal amountOver, BigDecimal amountUpTo,
                       BigDecimal annualRate) {
        static Slab of(DepositRateSlab s) {
            return new Slab(s.getTermOver(), s.getTermUpTo(), s.getAmountOver(), s.getAmountUpTo(), s.getAnnualRate());
        }
    }

    public static RateChartResponse of(DepositRateChart c, boolean inUse) {
        return new RateChartResponse(c.getId(), c.getProductId(), c.getName(), c.getTermType(), c.getEffectiveFrom(),
                c.getEffectiveTo(), inUse, c.getSlabs().stream().map(Slab::of).toList());
    }
}
