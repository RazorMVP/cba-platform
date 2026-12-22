package com.cba.product.dto;

import com.cba.product.LockInFrequencyType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A term deposit product's rate chart (deposit open items R). Slabs replace the chart's slabs on update. Each slab
 * covers terms over {@code termOver} up to and including {@code termUpTo} ({@code termType} units; no limit when
 * null) and amounts over {@code amountOver} up to and including {@code amountUpTo} (no limit when null).
 */
public record RateChartRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull LockInFrequencyType termType,
        @NotNull LocalDate effectiveFrom,
        LocalDate effectiveTo,
        @NotEmpty @Size(max = 100) List<@Valid @NotNull Slab> slabs) {

    @Schema(name = "RateChartSlabRequest")
    public record Slab(
            @NotNull @Min(0) Integer termOver,
            @Positive Integer termUpTo,
            @DecimalMin("0") BigDecimal amountOver,
            @Positive BigDecimal amountUpTo,
            @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal annualRate) {}
}
