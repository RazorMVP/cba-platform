package com.cba.deposit;

import com.cba.common.exception.CbaException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static com.cba.deposit.FixedDepositProduct.TermType.DAYS;
import static com.cba.deposit.FixedDepositProduct.TermType.MONTHS;
import static com.cba.deposit.FixedDepositProduct.TermType.WEEKS;
import static com.cba.deposit.FixedDepositProduct.TermType.YEARS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("AccountApplicationRules (A.1, D3a)")
class AccountApplicationRulesTest {

    private static void refused(Runnable r, String code) {
        assertThatThrownBy(r::run).isInstanceOfSatisfying(CbaException.class, e -> assertThat(e.getErrorCode()).isEqualTo(code));
    }

    @Test
    @DisplayName("terms in different units compare by the date they end on")
    void termAcrossUnits() {
        // From 1 January a month is 31 days, from 1 February 28 days (2027 is not a leap year).
        LocalDate jan1 = LocalDate.of(2027, 1, 1);
        LocalDate feb1 = LocalDate.of(2027, 2, 1);
        refused(() -> AccountApplicationRules.requireTermWithin(jan1, 30, DAYS, 1, MONTHS, null, null), "TERM_OUT_OF_RANGE");
        assertThatCode(() -> AccountApplicationRules.requireTermWithin(feb1, 30, DAYS, 1, MONTHS, null, null)).doesNotThrowAnyException();
        // 52 weeks is 364 days: a day short of 12 months; 53 weeks is past a year.
        refused(() -> AccountApplicationRules.requireTermWithin(jan1, 52, WEEKS, 12, MONTHS, 1, YEARS), "TERM_OUT_OF_RANGE");
        refused(() -> AccountApplicationRules.requireTermWithin(jan1, 53, WEEKS, 12, MONTHS, 1, YEARS), "TERM_OUT_OF_RANGE");
        assertThatCode(() -> AccountApplicationRules.requireTermWithin(jan1, 365, DAYS, 12, MONTHS, 1, YEARS)).doesNotThrowAnyException();
        assertThatCode(() -> AccountApplicationRules.requireTermWithin(jan1, 24, MONTHS, 3, MONTHS, 2, YEARS)).doesNotThrowAnyException();
        refused(() -> AccountApplicationRules.requireTermWithin(jan1, 25, MONTHS, 3, MONTHS, 2, YEARS), "TERM_OUT_OF_RANGE");
    }

    @Test
    @DisplayName("a term needs a positive period and a type; no maximum means open")
    void termNeedsPeriodAndType() {
        LocalDate d = LocalDate.of(2027, 1, 1);
        refused(() -> AccountApplicationRules.requireTermWithin(d, 0, MONTHS, 0, MONTHS, null, null), "TERM_OUT_OF_RANGE");
        refused(() -> AccountApplicationRules.requireTermWithin(d, 6, null, 0, MONTHS, null, null), "TERM_OUT_OF_RANGE");
        assertThatCode(() -> AccountApplicationRules.requireTermWithin(d, 600, MONTHS, 3, MONTHS, null, MONTHS)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("an amount must be positive and within the product's minimum and maximum, either of which may be open")
    void amount() {
        refused(() -> AccountApplicationRules.requireAmountWithin(BigDecimal.ZERO, null, null, "x"), "AMOUNT_OUT_OF_RANGE");
        refused(() -> AccountApplicationRules.requireAmountWithin(null, null, null, "x"), "AMOUNT_OUT_OF_RANGE");
        refused(() -> AccountApplicationRules.requireAmountWithin(new BigDecimal("99.99"), new BigDecimal("100"), null, "x"), "AMOUNT_OUT_OF_RANGE");
        refused(() -> AccountApplicationRules.requireAmountWithin(new BigDecimal("100.01"), null, new BigDecimal("100"), "x"), "AMOUNT_OUT_OF_RANGE");
        assertThatCode(() -> AccountApplicationRules.requireAmountWithin(new BigDecimal("100"), new BigDecimal("100"), new BigDecimal("100"), "x"))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a money command is 501 NOT_BUILT_YET")
    void notBuiltYet() {
        CbaException e = AccountApplicationRules.notBuiltYet("activate", "fixed deposit 001-FD-0000001");
        assertThat(e.getErrorCode()).isEqualTo("NOT_BUILT_YET");
        assertThat(e.getHttpStatus().value()).isEqualTo(501);
        assertThat(e.getMessage()).contains("activate", "001-FD-0000001", "moves money");
    }
}
