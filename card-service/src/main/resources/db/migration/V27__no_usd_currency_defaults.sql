-- C.4 — card-service: no silent USD.
--
-- V1 / V3 / V13 gave four currency columns DEFAULT 'USD', so a row written without a currency became a USD row:
-- a card limit (the card's issue currency, read by the balance endpoint since C.3), a prepaid wallet, an interchange
-- rate or a scheme fee (whose fixed fee then applies only to USD transactions — a naira fee silently skipped).
-- card-service doesn't know the bank's functional currency, so every writer now sets the currency explicitly
-- (CurrencyCodes.requireAlphabetic: 400 CURRENCY_REQUIRED / INVALID_CURRENCY) and a writer that forgets fails
-- NOT NULL instead of storing USD.
--
-- Existing rows are not changed: a USD row may be a real USD card, wallet, rate or fee (the seeded scheme rates are
-- USD rates), and there is nothing to tell a defaulted one from a chosen one.

ALTER TABLE card_limits       ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE prepaid_wallets   ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE interchange_rates ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE scheme_fees       ALTER COLUMN currency_code DROP DEFAULT;
