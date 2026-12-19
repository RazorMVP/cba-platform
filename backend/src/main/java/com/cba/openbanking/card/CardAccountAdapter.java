package com.cba.openbanking.card;

import com.cba.common.exception.CbaException;
import com.cba.common.money.CurrencyCodes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Maps card-service DTOs to UK Open Banking v3.1 response shapes.
 *
 * <p>This is the anti-corruption layer between the card domain and the OB API contract.
 * All shape translation lives here — {@link com.cba.openbanking.AccountInfoController}
 * calls these methods directly without knowing card-service internals.
 *
 * <p><b>Amounts (C.3).</b> OB amounts ({@code OBActiveOrHistoricCurrencyAndAmount}) are an ISO 4217
 * <b>alphabetic</b> code and a decimal amount in <b>major units</b>. card-service records card transactions as
 * ISO 8583 sends them — minor units and numeric codes (DE4/DE49, DE6/DE51) — so every amount is converted here,
 * with the currency's own number of decimals. A code that isn't ISO 4217 is never shown with a guessed currency.
 */
@Slf4j
public final class CardAccountAdapter {

    private CardAccountAdapter() {}

    /**
     * Maps a card to an OB Accounts resource.
     *
     * <pre>
     * accountType    → "Account" with accountSubType indicating card category
     * AccountId      → card UUID (used as the OB AccountId for balance/tx lookups)
     * Identification → "****{last4}" — never expose full PAN
     * Currency       → the card's currency (ISO 4217 alphabetic); left out when it can't be read
     * </pre>
     */
    public static Map<String, Object> toObAccount(CardServiceClient.CardDto card, String currencyCode) {
        String subType = switch (card.cardType() != null ? card.cardType() : "DEBIT") {
            case "CREDIT"  -> "CreditCard";
            case "PREPAID" -> "PrepaidCard";
            default        -> "DebitCard";
        };
        String maskedPan = "****" + (card.panSuffix() != null ? card.panSuffix() : "****");
        String expiry = formatExpiry(card.expiryDate());   // YYMM → MM/YY

        Map<String, Object> account = new LinkedHashMap<>();
        account.put("AccountId",      card.id() != null ? card.id().toString() : "");
        account.put("AccountType",    "Card");
        account.put("AccountSubType", subType);
        account.put("Status",         card.status() != null ? card.status() : "Unknown");
        account.put("AccountNumber",  maskedPan);
        account.put("ExpiryDate",     expiry);
        account.put("Product",        card.productName() != null ? card.productName() : "");
        Optional<Currency> currency = CurrencyCodes.parse(currencyCode);
        if (currency.isPresent()) {
            account.put("Currency", currency.get().getCurrencyCode());
        } else {
            log.warn("Card {} listed without Currency: its currency can't be read", card.id());
        }
        return account;
    }

    /**
     * Maps a card balance to an OB Balances resource, in the balance's own currency.
     *
     * <p>Credit cards use {@code CreditLine} type; debit/prepaid use {@code InterimAvailable}. A credit card with
     * no credit line (card-service has none yet) can spend nothing: {@code CreditLine} 0. Anything else without a
     * figure or a currency is {@code 503 CARD_BALANCE_UNAVAILABLE} — never a made-up zero.
     */
    public static Map<String, Object> toObBalance(UUID cardId, CardServiceClient.CardBalanceDto balance) {
        boolean credit = "CREDIT".equals(balance.cardType());
        Currency currency = CurrencyCodes.parse(balance.currencyCode())
                .orElseThrow(() -> balanceUnavailable(cardId));
        BigDecimal available = balance.availableBalance();
        if (available == null && !credit) throw balanceUnavailable(cardId);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("AccountId",            cardId.toString());
        result.put("Amount",               amount(available == null ? BigDecimal.ZERO : available.abs(), currency));
        result.put("CreditDebitIndicator", available != null && available.signum() < 0 ? "Debit" : "Credit");
        result.put("Type",                 credit ? "CreditLine" : "InterimAvailable");
        result.put("DateTime",             Instant.now().toString());
        return result;
    }

    /**
     * Maps a card authorization log entry to an OB Transaction resource, or empty when its currency can't be read
     * (logged; never shown in a guessed currency or the wrong unit).
     *
     * <p>{@code Amount} is what the card was charged: DE6/DE51 when the scheme sent them, else DE4/DE49. When that
     * differs from the merchant's currency, {@code CurrencyExchange} carries the merchant's amount
     * ({@code InstructedAmount}) and DE10 as {@code ExchangeRate}.
     *
     * <p>Only approved transactions ({@code responseCode = "00"}) are surfaced as booked;
     * declined authorizations are surfaced as {@code Pending}.
     */
    public static Optional<Map<String, Object>> toObTransaction(String cardId, CardServiceClient.CardAuthDto auth) {
        Optional<Currency> txCurrency = CurrencyCodes.parse(auth.currencyCode());
        boolean billed = auth.billingAmount() != null && auth.billingCurrencyCode() != null;
        Optional<Currency> cardCurrency = billed ? CurrencyCodes.parse(auth.billingCurrencyCode()) : txCurrency;
        BigDecimal cardMinor = billed ? auth.billingAmount() : auth.amount();
        if (cardCurrency.isEmpty() || cardMinor == null) {
            log.warn("Card {} authorization {} left out of Open Banking transactions: currency {} / {} can't be read",
                    cardId, auth.id(), auth.currencyCode(), auth.billingCurrencyCode());
            return Optional.empty();
        }

        boolean approved = "00".equals(auth.responseCode());
        String merchant  = auth.merchantName() != null ? auth.merchantName() : "";
        Map<String, Object> tx = new LinkedHashMap<>();
        tx.put("TransactionId",          auth.id() != null ? auth.id().toString() : "");
        tx.put("AccountId",              cardId);
        tx.put("CreditDebitIndicator",   auth.financial() ? "Debit" : "Credit");
        tx.put("Status",                 approved ? "Booked" : "Pending");
        tx.put("BookingDateTime",        auth.createdAt() != null ? auth.createdAt().toString() : Instant.now().toString());
        tx.put("Amount",                 amount(fromMinor(cardMinor, cardCurrency.get()), cardCurrency.get()));
        if (billed && txCurrency.isPresent() && auth.amount() != null && !txCurrency.get().equals(cardCurrency.get())) {
            tx.put("CurrencyExchange", currencyExchange(auth, txCurrency.get(), cardCurrency.get()));
        }
        tx.put("TransactionInformation", merchant);
        tx.put("MerchantDetails",        Map.of("MerchantName", merchant,
                                                "MerchantCategoryCode", auth.mcc() != null ? auth.mcc() : ""));
        tx.put("SupplementaryData",      Map.of("STAN", auth.stan() != null ? auth.stan() : "",
                                                "RRN",  auth.rrn()  != null ? auth.rrn()  : "",
                                                "ResponseCode", auth.responseCode() != null ? auth.responseCode() : ""));
        return Optional.of(tx);
    }

    /** {@code 503 CARD_BALANCE_UNAVAILABLE}: card-service (or the debit card's account) couldn't give a balance. */
    public static CbaException balanceUnavailable(UUID cardId) {
        return new CbaException("CARD_BALANCE_UNAVAILABLE",
                "The balance of card " + cardId + " can't be read right now; try again later",
                HttpStatus.SERVICE_UNAVAILABLE);
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * OB amount: the code and the amount with at least the currency's own decimals (JPY 0, NGN 2, KWD 3) and never
     * fewer than it has — a ledger balance carrying accrued interest to 4 decimals is shown exactly, not rounded
     * (OB allows up to 5). The caller passes it unsigned; the sign goes in {@code CreditDebitIndicator}.
     */
    public static Map<String, Object> amount(BigDecimal major, Currency currency) {
        int scale = Math.max(digits(currency), Math.max(major.stripTrailingZeros().scale(), 0));
        return Map.of("Amount", major.setScale(scale, RoundingMode.UNNECESSARY).toPlainString(),
                      "Currency", currency.getCurrencyCode());
    }

    /** ISO 8583 minor units (DE4, DE6) → major units of the currency. */
    static BigDecimal fromMinor(BigDecimal minor, Currency currency) {
        return minor.movePointLeft(digits(currency));
    }

    /**
     * OB {@code CurrencyExchange}: the merchant's currency is the source, the card's the target. DE10 is
     * "the factor used to convert the transaction amount to the cardholder billing amount": its first digit is
     * the number of decimals of the remaining seven. Without a readable DE10 the rate is DE6 ÷ DE4 in major units.
     */
    private static Map<String, Object> currencyExchange(CardServiceClient.CardAuthDto auth, Currency source,
                                                        Currency target) {
        BigDecimal instructed = fromMinor(auth.amount(), source);
        BigDecimal rate = de10(auth.conversionRate());
        if (rate == null && instructed.signum() != 0) {
            rate = fromMinor(auth.billingAmount(), target).divide(instructed, 8, RoundingMode.HALF_UP);
        }
        Map<String, Object> fx = new LinkedHashMap<>();
        fx.put("SourceCurrency", source.getCurrencyCode());
        fx.put("TargetCurrency", target.getCurrencyCode());
        fx.put("UnitCurrency",   source.getCurrencyCode());
        if (rate != null) fx.put("ExchangeRate", rate.stripTrailingZeros().toPlainString());
        fx.put("InstructedAmount", amount(instructed, source));
        return fx;
    }

    /** DE10 ({@code n8}: one digit = decimals, then seven digits) as a rate; null when it isn't that. */
    static BigDecimal de10(String de10) {
        if (de10 == null || de10.length() != 8 || !de10.chars().allMatch(Character::isDigit)) return null;
        BigDecimal value = new BigDecimal(de10.substring(1)).movePointLeft(de10.charAt(0) - '0');
        return value.signum() == 0 ? null : value;
    }

    private static int digits(Currency currency) {
        return Math.max(currency.getDefaultFractionDigits(), 0);
    }

    /** Converts card expiry from {@code YYMM} (ISO 8583 DE14) to {@code MM/YY} display format. */
    private static String formatExpiry(String yymm) {
        if (yymm == null || yymm.length() != 4) return "";
        return yymm.substring(2) + "/" + yymm.substring(0, 2);   // YYMM → MM/YY
    }
}
