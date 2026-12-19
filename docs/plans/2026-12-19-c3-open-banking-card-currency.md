# C.3 — Open Banking reports every card amount in the card's real currency

> Status: **approved** 2026-12-19 (user: "go C.3", decisions D1a D2a D3a D4a as recommended). Follows C.1 (#376/#377) and C.2 (#378).

## Context

TPPs and customers read cards through the AISP and CBPII endpoints. Every card amount they receive is wrong in currency, and the transaction amounts are also wrong in size. Read from the code on 2026-12-19:

1. **Card balance:** always `"Currency": "840"`.
   - `AccountInfoController.deriveCurrency` returns a constant.
   - When card-service can't be reached, the balance is a made-up `"0.00"`.
   - `CardAccountAdapter.toObBalance` falls back to `"USD"`.
   - The cause: card-service's `BalanceResult(availableBalance, cardType)` carries no currency, although it has one:
     - debit: the backend's `CardFunds.currencyCode`;
     - prepaid: `prepaid_wallets.currency_code`.
2. **Card transactions are off by 100×** and carry a numeric code.
   - `toObTransaction` copies `authorization_log.amount` (DE4, minor units) and `currency_code` (DE49, numeric).
   - Result: a ₦25.00 purchase reads `"2500.0000"` / `"566"`. Without a code it reads `"840"`.
   - It also shows the merchant's amount (DE4), not what the card was charged (DE6/DE51, cont. 57).
3. **Card accounts in `GET /accounts` have no `Currency`.** UK OB v3.1 `OBAccount6` requires it.
4. **CBPII funds confirmation ignores currency.** `ConsentService.confirmFunds` compares the amounts only.
   - "Is USD 100 available?" against an NGN account holding 150 answers `true`.
   - The bank-account path also compares the **ledger** balance. It ignores holds and the minimum-balance floor, so it can say yes to money the customer can't spend.
5. **Bank-account balance shape is mislabelled.**
   - The ledger balance is labelled `ClosingAvailable`.
   - An overdrawn account shows `"-500.00"` with `CreditDebitIndicator: "Credit"`. OB amounts are unsigned, and the indicator carries the sign.

UK OB v3.1 `OBActiveOrHistoricCurrencyAndAmount` is an **ISO 4217 alphabetic** code with a decimal amount in major units. A numeric code or minor units breaks every TPP that reads it.

## Decisions (recommendation first)

- **D1 — CBPII when the asked currency ≠ the account's/card's:**
  - **a: `400 CURRENCY_MISMATCH`, naming the account currency (recommended).** The question can't be answered without a rate. Same code as PISP (cont. 56).
  - b: `fundsAvailable: false`. That misleads the TPP into reading "insufficient".
- **D2 — CBPII on a bank account:**
  - **a: available funds = balance − active holds − floor (or + overdraft), from `AccountService.cardFunds` (recommended).** It is exactly what a card authorization or a transfer may spend. A frozen or locked-in account answers `false`.
  - b: keep the ledger balance.
- **D3 — card balance that can't be read:**
  - **a: no made-up figure (recommended).** card-service unreachable, or a debit card's backend account unreachable, gives `503 CARD_BALANCE_UNAVAILABLE`.
  - Known zeros stay zeros: a never-loaded prepaid wallet, and a credit card with no credit line. Both are shown as 0 in the card's currency.
- **D4 — bank-account balance shape:**
  - **a: two balances (recommended):**
    - `InterimBooked` = ledger;
    - `InterimAvailable` = available (D2).
  - Both are unsigned, and the indicator is `Debit` when negative.
  - b: keep one `ClosingAvailable` entry, only fixing the sign.

## The change (one PR, branch `fix/c3-open-banking-card-currency`)

**Commit A — before (tests pass on today's code):**
- `AccountInfoControllerTest` pins today's output: card balance `"840"`, card transaction `"2500.0000"` / `"566"`, no `Currency` on card accounts.
- `ConsentServiceTest` pins that USD 100 against NGN 150 → `true`, and that holds are ignored.

**Commit B — the fix.**

*card-service:*
- **`CardAuthorizationService.BalanceResult(availableBalance, cardType, currencyCode)`**, with an ISO alphabetic code:
  - DEBIT: `BackendFunds.currencyCode`. Backend unreachable → balance and currency both null.
  - PREPAID: the wallet's currency. No wallet yet → `0` in the card's issue currency, which is `card_limits.currency_code`, required since issue (`CardService:109`). It is normalised to alphabetic with the existing `CardAuthorizationService.currency(String)`.
  - CREDIT: null balance (no line), card's issue currency.
- `CardOpenApiSnapshotTest` regenerated. `card-api-reference.html` `/balance` row updated.
- A unit test per card type.

*backend:*
- **`CardServiceClient`:**
  - `CardBalanceDto` gains `currencyCode`.
  - `CardAuthDto` gains `billingAmount`, `billingCurrencyCode`, `conversionRate`. They are already serialised by the `AuthorizationLog` getters.
  - card-service's history response is unchanged, so no other consumer moves.
- **`CardAccountAdapter`:**
  - **`toObTransaction`:**
    - Amount = the card side (DE6/DE51 when present, else DE4/DE49), converted to **major units** with `Currency.getDefaultFractionDigits()`. The code is converted numeric → alphabetic.
    - When the card currency differs from the transaction currency, it adds `CurrencyExchange {SourceCurrency, TargetCurrency, UnitCurrency, ExchangeRate (from DE10), InstructedAmount}`.
    - A code that isn't ISO 4217 means the transaction is left out and logged WARN with its id, never shown in the wrong unit.
    - A shared helper does the numeric/alphabetic conversion. The parsing lives in `common.money.CurrencyCodes` (new `alphabetic(String)`), next to `require`.
  - **`toObBalance`:** the currency comes from the DTO, with no default. CREDIT without a line shows `CreditLine` 0.
  - **`toObAccount`:** adds `Currency`.
    - Debit cards: the linked backend account's currency, read from `AccountRepository` (a local read, no call).
    - Prepaid and credit: the card-service balance currency.
    - Unreadable → the field is omitted and logged. No guess.
- **`AccountInfoController`:**
  - `deriveCurrency` is deleted.
  - Card balance follows D3. Bank balance follows D4: `AccountService.cardFunds` for available, and `abs()` plus `Debit` when negative.
- **`ConsentService.confirmFunds`:**
  - Currency check (D1) on both paths, before any comparison.
  - The bank path uses `AccountService.cardFunds(...).availableBalance()` (D2).
  - The card path: null balance → `503 CARD_BALANCE_UNAVAILABLE` (it was a 404).
- **Tests:**
  - Commit A's tests flip to the right values.
  - New cases: DE6/DE51 transaction with `CurrencyExchange`; JPY (0 decimals) and KWD (3); an overdrawn bank balance; CBPII mismatch, hold and floor.
  - `CardServiceClientIntegrationTest` stubs carry the new fields.
  - `OpenApiSnapshotTest` regenerated.

*Docs:*
- `api-reference.html` AISP/CBPII sections and examples, the matrix, and the Postman AISP/CBPII requests: alphabetic codes, major units, `CurrencyExchange`, the two bank balances, the new 400/503. Noted as a breaking response change for TPPs. Copied to `docs-site/static/`.
- `card-api-reference.html` `/balance` row.
- CLAUDE.md:
  - Open Banking module: OB amounts are alphabetic ISO codes in major units, and the card amount is the card side.
  - Multi-Currency section: C.3 is done.
  - Version rows.
- cba-log entry. Plan copied to `docs/plans/` and indexed.

## Not in C.3

- **A.1** (FD/RD/share accounts) and **Z.1** (backend "today" in UTC) stay next, unchanged.
- **Found, raised:** `prepaid_wallets.currency_code` and `card_limits` still carry `DEFAULT 'USD'`. The `PrepaidWallet` initializer `= "USD"` is never reached, because every wallet is created with its load's currency.
  - Removing these is card-service's own "no silent USD" pass, the same as C.1 did for the backend.
  - Proposed as **C.4**, after Z.1.

## Verification

- Commit A: the new tests pass on old code, showing `840` / `2500.0000` / `true`. After B they assert the right values and fail if the old mapping returns.
- backend: `./mvnw clean verify -Pfull-integration` (coverage ≥ 70 %), `spotbugs:check`, `OpenApiSnapshotTest` diff reviewed.
- card-service: `./mvnw clean verify -Pfull-integration`, snapshot diff reviewed.
- Local stack check:
  - an NGN prepaid card and a USD debit card;
  - `GET /open-banking/v3.1/accounts/{card}/balances` and `/transactions` show `NGN` / `USD` in major units;
  - a CBPII USD question on the NGN card gives `400 CURRENCY_MISMATCH`.
- Gate grep and docs. All 8 required checks green. Merge only on "merge N".

## As built

- **card-service:** `CardService.issueCurrency(card)` reads `card_limits.currency_code` as recorded; `CardAuthorizationService.getAvailableBalance` normalises every code to alphabetic. The unused `getPrepaidBalance` was removed.
- **Found while building, fixed in both services:**
  - The numeric-code lookup (`CardAuthorizationService.currency`, new `CurrencyCodes.parse`) matched `"000"`: the JDK reports 0 for its currencies without an ISO number.
  - It also picked an arbitrary currency for a number two JDK codes share (532 ANG/XCG, 891). Now `"000"` is no currency, and a shared number takes the alphabetically first code, deterministically; each pair has the same decimals.
- **Card balance type:** `InterimAvailable`, as for bank accounts. `ClosingAvailable` (an end-of-day figure) was wrong for a live balance.
- **`CardAccountAdapter.amount`:** never rounds. It shows at least the currency's decimals and keeps any more, because a ledger balance with 4-decimal accrued interest must be shown exactly (OB allows 5).
- **Web:** the card detail screen's Available Balance tile now shows the card-service figure in its currency through the `money` pipe, and "—" when there is none. It printed a bare number, and nothing at all for null.
- **New `OpenBankingCurrencyIT`:** real HTTP, Postgres and a real hold. KES 1,000 with 900 held gives `InterimBooked` 1000.00 and `InterimAvailable` 100.00. CBPII 150 → false, 100 → true, USD → `400 CURRENCY_MISMATCH`.
