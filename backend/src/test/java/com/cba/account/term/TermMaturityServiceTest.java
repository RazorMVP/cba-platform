package com.cba.account.term;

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

/** Withholding tax on term deposit interest (PR 3b, D4a): rate from configuration, the currency's minor units. */
@DisplayName("TermMaturityService — withholding tax")
class TermMaturityServiceTest {

    final GlobalConfigurationRepository config = mock(GlobalConfigurationRepository.class);
    final TermMaturityService service = new TermMaturityService(null, null, null, null, null, null, null, config,
            null, null);

    @Test
    @DisplayName("10 % of the interest, rounded half-up to the currency's minor unit")
    void roundsToMinorUnits() {
        rate(10L, true);
        assertThat(service.withholdingTax(deposit("NGN", false), new BigDecimal("1234.5650")))
                .isEqualByComparingTo("123.46");
        assertThat(service.withholdingTax(deposit("JPY", false), new BigDecimal("1234.5000")))
                .as("no minor unit").isEqualByComparingTo("123");
        assertThat(service.withholdingTax(deposit("KWD", false), new BigDecimal("10.0005")))
                .as("three decimals").isEqualByComparingTo("1.000");
    }

    @Test
    @DisplayName("nothing for an exempt customer, a disabled or missing setting, or no interest")
    void none() {
        rate(10L, true);
        assertThat(service.withholdingTax(deposit("USD", true), new BigDecimal("250"))).isZero();
        assertThat(service.withholdingTax(deposit("USD", false), BigDecimal.ZERO)).isZero();
        rate(10L, false);
        assertThat(service.withholdingTax(deposit("USD", false), new BigDecimal("250"))).isZero();
        when(config.findByName(TermMaturityService.WITHHOLDING_TAX_CONFIG)).thenReturn(Optional.empty());
        assertThat(service.withholdingTax(deposit("USD", false), new BigDecimal("250"))).isZero();
    }

    void rate(Long percent, boolean enabled) {
        GlobalConfiguration c = new GlobalConfiguration();
        c.setNumericValue(percent);
        c.setEnabled(enabled);
        when(config.findByName(TermMaturityService.WITHHOLDING_TAX_CONFIG)).thenReturn(Optional.of(c));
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
