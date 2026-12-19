package com.cba.common.money;

import com.cba.common.exception.CbaException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThatCode;

@DisplayName("CurrencyCodes — ISO 4217 codes only, never a silent default (C.1)")
class CurrencyCodesTest {

    @Test
    @DisplayName("trims and upper-cases a real ISO 4217 code")
    void normalises() {
        assertThat(CurrencyCodes.require(" ngn ", "currencyCode")).isEqualTo("NGN");
        assertThat(CurrencyCodes.require("KES", "currencyCode")).isEqualTo("KES");
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"NGA", "naira", "566", "US", "USDX", "N1N", " "})
    @DisplayName("anything else is 400 INVALID_CURRENCY, naming the field")
    void refuses(String code) {
        assertThatThrownBy(() -> CurrencyCodes.require(code, "stringValue"))
                .isInstanceOf(CbaException.class)
                .hasMessageContaining("stringValue")
                .extracting("errorCode").isEqualTo("INVALID_CURRENCY");
    }

    @Test
    @DisplayName("a product's currency can't change once something uses it: 409 PRODUCT_CURRENCY_IN_USE")
    void productCurrencyLockedInUse() {
        assertThatThrownBy(() -> CurrencyCodes.requireUnchangedWhenInUse("KES", "USD", true, "Loan product X"))
                .isInstanceOf(CbaException.class)
                .extracting("errorCode").isEqualTo("PRODUCT_CURRENCY_IN_USE");
        assertThatCode(() -> CurrencyCodes.requireUnchangedWhenInUse("KES", "KES", true, "X")).doesNotThrowAnyException();
        assertThatCode(() -> CurrencyCodes.requireUnchangedWhenInUse("KES", "USD", false, "X")).doesNotThrowAnyException();
        assertThatCode(() -> CurrencyCodes.requireUnchangedWhenInUse(null, "USD", true, "X")).doesNotThrowAnyException();
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"566,NGN", "840,USD", "392,JPY", "ngn,NGN", " KES ,KES"})
    @DisplayName("parse (card data): numeric DE49/DE51 or alphabetic, any case → the currency")
    void parsesCardCodes(String code, String expected) {
        assertThat(CurrencyCodes.parse(code)).hasValueSatisfying(c -> assertThat(c.getCurrencyCode()).isEqualTo(expected));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"ABC", "000", "56", "5660", "N1N"})
    @DisplayName("parse: anything that isn't an ISO 4217 code is empty — never a guess")
    void parseRefusesNonIso(String code) {
        assertThat(CurrencyCodes.parse(code)).isEmpty();
    }

    @Test
    @DisplayName("parse: a number two JDK codes share (532 ANG/XCG) gives the same answer every time")
    void parseSharedNumberDeterministic() {
        assertThat(CurrencyCodes.parse("532")).hasValueSatisfying(c -> assertThat(c.getCurrencyCode()).isEqualTo("ANG"));
    }
}
