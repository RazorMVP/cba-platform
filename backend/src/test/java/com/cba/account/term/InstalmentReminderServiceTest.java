package com.cba.account.term;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class InstalmentReminderServiceTest {

    @Test
    void amountUsesTheCurrencysDigits() {
        assertThat(InstalmentReminderService.amount(new BigDecimal("50000"), "NGN")).isEqualTo("50,000.00");
        assertThat(InstalmentReminderService.amount(new BigDecimal("1500"), "JPY")).isEqualTo("1,500");
        assertThat(InstalmentReminderService.amount(new BigDecimal("12.5"), "KWD")).isEqualTo("12.500");
    }
}
