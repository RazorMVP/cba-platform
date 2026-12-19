package com.cba.accounting;

import com.cba.common.exception.CbaException;
import com.cba.common.money.CurrencyCodes;
import com.cba.system.GlobalConfigurationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * The ledger's single functional currency (IAS 21 §8, §17), from the global
 * configuration seeded by V54. Postings that value anything in it reject when it is
 * not configured, rather than guessing.
 */
@Component
@RequiredArgsConstructor
public class FunctionalCurrency {

    public static final String CONFIG_NAME = "functional-currency";

    private final GlobalConfigurationRepository globalConfigRepository;

    /** The ISO 4217 code, upper case; throws {@code FUNCTIONAL_CURRENCY_NOT_CONFIGURED}. */
    public String get() {
        return globalConfigRepository.findByName(CONFIG_NAME)
                .filter(c -> c.isEnabled() && c.getStringValue() != null && !c.getStringValue().isBlank())
                .map(c -> c.getStringValue().trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> CbaException.badRequest("FUNCTIONAL_CURRENCY_NOT_CONFIGURED",
                        "Global configuration '" + CONFIG_NAME + "' (the bank's currency) must be set"));
    }

    /**
     * The currency a record being created or edited gets: the code the request sent (must be
     * ISO 4217), else the one the record already has (an edit that leaves it out keeps it), else
     * the bank's own currency. Never a hard-coded default — a bank in Lagos is not in USD.
     */
    public String resolve(String requested, String current) {
        if (requested != null && !requested.isBlank()) {
            return CurrencyCodes.require(requested, "currencyCode");
        }
        return current != null ? current : get();
    }
}
