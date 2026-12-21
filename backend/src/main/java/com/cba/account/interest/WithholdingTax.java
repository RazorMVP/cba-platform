package com.cba.account.interest;

import com.cba.account.Account;
import com.cba.system.GlobalConfiguration;
import com.cba.system.GlobalConfigurationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Currency;

/**
 * Withholding tax on deposit interest — term deposits (3b, D4a) and savings (deposit open items W2a): one setting and one
 * exemption for both, since it is the same income under the same law (Deduction of Tax at Source (Withholding)
 * Regulations 2024; Nigeria Tax Administration Act 2025 s.51). Taken when interest is credited to the customer.
 */
@Component
@RequiredArgsConstructor
public class WithholdingTax {

    /** Whole percent; disabled or unset = no withholding tax. */
    public static final String CONFIG = "withholding-tax-on-deposit-interest";

    private final GlobalConfigurationRepository globalConfigRepository;

    /** Tax on {@code interest}, in the account currency's minor units; zero when exempt, switched off or nothing paid. */
    public BigDecimal on(Account account, BigDecimal interest) {
        if (interest.signum() <= 0 || account.getCustomer().isWithholdingTaxExempt()) return BigDecimal.ZERO;
        long percent = globalConfigRepository.findByName(CONFIG)
                .filter(c -> c.isEnabled() && c.getNumericValue() != null)
                .map(GlobalConfiguration::getNumericValue)
                .orElse(0L);
        if (percent <= 0) return BigDecimal.ZERO;
        return interest.multiply(BigDecimal.valueOf(percent))
                .divide(BigDecimal.valueOf(100), minorDigits(account), RoundingMode.HALF_UP);
    }

    /** The account currency's decimal places (2 for NGN and USD, 0 for JPY). */
    public static int minorDigits(Account account) {
        return Math.max(0, Currency.getInstance(account.getCurrencyCode()).getDefaultFractionDigits());
    }
}
