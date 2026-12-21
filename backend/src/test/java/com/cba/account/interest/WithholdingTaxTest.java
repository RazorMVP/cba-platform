package com.cba.account.interest;

import com.cba.account.Account;
import com.cba.customer.Customer;
import com.cba.system.GlobalConfiguration;
import com.cba.system.GlobalConfigurationRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Withholding tax on deposit interest (3b D4a, deposit open items W2a): rate from configuration, the currency's minor units. */
@DisplayName("WithholdingTax — deposit interest")
class WithholdingTaxTest {

    final GlobalConfigurationRepository config = mock(GlobalConfigurationRepository.class);
    final WithholdingTax service = new WithholdingTax(config);

    @Test
    @DisplayName("10 % of the interest, rounded half-up to the currency's minor unit")
    void roundsToMinorUnits() {
        rate(10L, true);
        assertThat(service.on(deposit("NGN", false), new BigDecimal("1234.5650")))
                .isEqualByComparingTo("123.46");
        assertThat(service.on(deposit("JPY", false), new BigDecimal("1234.5000")))
                .as("no minor unit").isEqualByComparingTo("123");
        assertThat(service.on(deposit("KWD", false), new BigDecimal("10.0005")))
                .as("three decimals").isEqualByComparingTo("1.000");
    }

    @Test
    @DisplayName("nothing for an exempt customer, a disabled or missing setting, or no interest")
    void none() {
        rate(10L, true);
        assertThat(service.on(deposit("USD", true), new BigDecimal("250"))).isZero();
        assertThat(service.on(deposit("USD", false), BigDecimal.ZERO)).isZero();
        rate(10L, false);
        assertThat(service.on(deposit("USD", false), new BigDecimal("250"))).isZero();
        when(config.findByName(WithholdingTax.CONFIG)).thenReturn(Optional.empty());
        assertThat(service.on(deposit("USD", false), new BigDecimal("250"))).isZero();
    }

    void rate(Long percent, boolean enabled) {
        GlobalConfiguration c = new GlobalConfiguration();
        c.setNumericValue(percent);
        c.setEnabled(enabled);
        when(config.findByName(WithholdingTax.CONFIG)).thenReturn(Optional.of(c));
    }

    static Account deposit(String currency, boolean exempt) {
        Customer customer = new Customer();
        customer.setWithholdingTaxExempt(exempt);
        Account account = new Account();
        account.setCustomer(customer);
        account.setCurrencyCode(currency);
        return account;
    }
}
