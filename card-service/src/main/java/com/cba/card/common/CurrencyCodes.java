package com.cba.card.common;

import java.util.Comparator;
import java.util.Currency;
import java.util.Locale;

/**
 * ISO 4217 currency codes as card-service receives them: numeric on the wire (DE49 {@code "566"}) and alphabetic
 * from people and partners ({@code "NGN"}).
 *
 * <p>card-service doesn't know the bank's functional currency (that lives in the backend), so a currency it isn't
 * given is never filled in: {@link #requireAlphabetic} refuses it (C.4 — until then several paths defaulted to
 * USD).
 */
public final class CurrencyCodes {

    private CurrencyCodes() {}

    /** The currency of a numeric ({@code "840"}) or alphabetic ({@code "USD"}) code; null if it isn't one. */
    public static Currency parse(String code) {
        if (code == null || code.isBlank()) return null;
        String c = code.trim();
        if (c.chars().allMatch(Character::isDigit)) {
            int numeric = Integer.parseInt(c);
            // "000" is no currency (the JDK reports 0 for codes without an ISO number); a number shared by an old
            // and a new code (532 ANG/XCG, 891) takes the alphabetically first, so the answer never depends on set
            // order.
            if (numeric <= 0) return null;
            return Currency.getAvailableCurrencies().stream()
                    .filter(cur -> cur.getNumericCode() == numeric)
                    .min(Comparator.comparing(Currency::getCurrencyCode)).orElse(null);
        }
        try {
            return Currency.getInstance(c.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * The alphabetic form of a required currency code, numeric or alphabetic.
     *
     * @throws CbaException {@code 400 CURRENCY_REQUIRED} when blank, {@code 400 INVALID_CURRENCY} when it isn't an
     *                      ISO 4217 code
     */
    public static String requireAlphabetic(String code) {
        if (code == null || code.isBlank()) {
            throw CbaException.badRequest("CURRENCY_REQUIRED",
                    "currencyCode is required (ISO 4217, e.g. NGN or 566) — card-service never assumes one");
        }
        Currency currency = parse(code);
        if (currency == null) {
            throw CbaException.badRequest("INVALID_CURRENCY", "currencyCode is not an ISO 4217 currency code");
        }
        return currency.getCurrencyCode();
    }
}
