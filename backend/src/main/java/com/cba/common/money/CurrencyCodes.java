package com.cba.common.money;

import com.cba.common.exception.CbaException;

import java.util.Currency;
import java.util.Locale;

/**
 * ISO 4217 alphabetic currency codes as the platform stores them: three upper-case letters
 * that {@link Currency} knows. Anything else is a client error, never a silent default.
 */
public final class CurrencyCodes {

    private CurrencyCodes() {}

    /**
     * The code trimmed and upper-cased; {@code 400 INVALID_CURRENCY} when it is blank or not an
     * ISO 4217 code (e.g. {@code NGA}, {@code naira}, {@code 566} — numeric codes are the card
     * wire format, not what the ledger stores).
     */
    public static String require(String code, String field) {
        String normalised = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (normalised.length() == 3 && normalised.chars().allMatch(c -> c >= 'A' && c <= 'Z')) {
            try {
                return Currency.getInstance(normalised).getCurrencyCode();
            } catch (IllegalArgumentException notIso) {
                // falls through to the refusal below
            }
        }
        throw CbaException.badRequest("INVALID_CURRENCY",
                field + " must be an ISO 4217 currency code (three letters, e.g. NGN)");
    }

    /**
     * Refuses to change a product's currency once anything uses it: its accounts or loans are
     * in that currency, and its amounts (minimum balance, limits, fees) are denominated in it.
     */
    public static void requireUnchangedWhenInUse(String current, String next, boolean inUse, String what) {
        if (inUse && current != null && !current.equals(next)) {
            throw CbaException.conflict("PRODUCT_CURRENCY_IN_USE",
                    what + " is in " + current + " and already in use; create a new product for " + next);
        }
    }
}
