package com.cba.card.common;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("CurrencyCodes (C.4) — numeric or alphabetic in, alphabetic out, never a guess")
class CurrencyCodesTest {

    @Test
    void numericAndAlphabeticGiveTheSameCurrency() {
        assertThat(CurrencyCodes.requireAlphabetic("566")).isEqualTo("NGN");
        assertThat(CurrencyCodes.requireAlphabetic(" ngn ")).isEqualTo("NGN");
        assertThat(CurrencyCodes.requireAlphabetic("840")).isEqualTo("USD");
    }

    @Test
    void missingCurrencyIsRefusedNotDefaulted() {
        for (String blank : new String[] {null, "", "   "}) {
            assertThatThrownBy(() -> CurrencyCodes.requireAlphabetic(blank))
                    .isInstanceOfSatisfying(CbaException.class,
                            e -> assertThat(e.getCode()).isEqualTo("CURRENCY_REQUIRED"));
        }
    }

    @Test
    void unknownCodesAreRefused() {
        for (String bad : new String[] {"XYZ", "000", "001", "US", "NGNN"}) {
            assertThatThrownBy(() -> CurrencyCodes.requireAlphabetic(bad)).as(bad)
                    .isInstanceOfSatisfying(CbaException.class,
                            e -> assertThat(e.getCode()).isEqualTo("INVALID_CURRENCY"));
        }
    }

    @Test
    void parseKeepsItsContract() {
        assertThat(CurrencyCodes.parse(null)).isNull();
        assertThat(CurrencyCodes.parse("000")).isNull();
        assertThat(CurrencyCodes.parse("532").getCurrencyCode())
                .as("a number two codes share resolves to the alphabetically first").isEqualTo("ANG");
    }
}
