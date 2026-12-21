package com.cba.card.interchange;

import com.cba.card.card.CardType;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;

public record InterchangeRateRequest(
        @NotBlank String scheme,

        @NotNull CardType cardType,

        /** Optional — null means applies to all MCCs. */
        String mccCategory,

        @NotNull TransactionType transactionType,

        @NotNull ChannelType channel,

        @NotNull @DecimalMin("0.0") BigDecimal ratePercent,

        @NotNull @DecimalMin("0.0") BigDecimal fixedFee,

        /** ISO 4217 currency of {@code fixedFee} (NGN or 566; stored alphabetic). Required — no default (C.4). */
        @Schema(requiredMode = Schema.RequiredMode.REQUIRED, example = "NGN") String currencyCode,

        @NotNull LocalDate effectiveFrom,

        /** Null = indefinitely active. */
        LocalDate effectiveTo,

        boolean active
) {}
