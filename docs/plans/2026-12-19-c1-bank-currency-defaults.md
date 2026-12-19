> Status: approved 2026-12-19 ("go C.1"). C.1a built (cont. 122), C.1b built (cont. 123) — see "as built" at the end; C.2 and C.3 next. Body below copied verbatim from the plan-mode file.

# C.1 — new things start in the bank's own currency, not USD

> Status: draft 2026-12-19. User: "go C.1". Follows #375 (3a-3b, which fixed the loan screens' display).
> After approval: copy to `docs/plans/2026-12-19-c1-bank-currency-defaults.md`, commit with PR C.1a.

## Context

The user asked why loan detail showed USD and expected the currency to come from the admin settings. #375 fixed the display. This plan fixes where USD gets **written**: when a create request leaves the currency out, the system silently stores USD. Mapping it found more than the seven places listed after #375.

**What's wrong today (all read from the code, 2026-12-19)**

1. **Create paths fall back to `"USD"`:**
   - `ProductService:133,214` (loan and deposit products), `ShareService:217`, `TellerService:147` (teller session), `TreasuryService:147,162`, `LoanExtensionService:117` (collateral).
   - FD, RD and charge products copy `req.currencyCode()` as-is. Null therefore hits the NOT NULL column and returns a 500, not a 400.
2. **17 entities start with `currencyCode = "USD"`** (`Account`, `Transaction`, `LoanProduct`, `DepositProduct`, `TellerSession`, `CashTransaction`, …), and **25 columns have `DEFAULT 'USD'`** (V1, V5, V8, V12–V16, V37). Any path that forgets to set the currency gets USD without an error.
3. **A new account takes the tenant's currency, not its product's.**
   - `AccountService:80`: the request's code, else `TenantService.getBaseCurrency(X-Tenant-ID)`, which itself returns USD for an unknown tenant.
   - The request may also choose any currency. Demo account `002-SAV-0000002` is USD on a KES product. The account page then shows the product's KES minimum balance labelled USD (`account-detail.html:135`), and the withdrawal floor applies that number in USD.
4. **The bank's currency can be changed at any time.**
   - `functional-currency` (Global Config) is what IAS 21 calls the ledger's one functional currency. Its seed (V54) says "trap door: changing it later is a change of functional currency (IAS 21 §35)".
   - But `SystemConfigService.updateConfig` accepts any text, at any time. A typo ("NGA") would stop every FX posting. A change after postings revalues every FX position in a new currency without the IAS 21 §35–37 translation.
   - Once it becomes the default for everything new (this plan), that gap matters more.
5. **Web forms pre-fill `USD`:**
   - loan, deposit, FD, RD and share products; charges; journal entry; teller session; treasury placement/interbank; liquidity view; external payment; interchange rate; scheme report; dispute.
   - The new-account form also lets anyone type any currency.
6. **Found on the way, separate fixes (PRs C.2, C.3 below):**
   - The dashboard adds balances in different currencies into one figure and labels it USD (`DashboardController` → `sumAllActiveBalances`, `countAndSumByType`, schedule sums; `dashboard.ts:67`).
   - Open Banking card balances always report currency `"840"` (`AccountInfoController.deriveCurrency`), numeric, where UK OB expects alphabetic codes; card transactions too (`CardAccountAdapter:83`).

**The bank's own currency is `FunctionalCurrency.get()`** (`accounting/FunctionalCurrency.java`, global config `functional-currency`). The admin sees it under System → Global Config.
- ⚠️ **In the demo database it is USD**, seeded from the default tenant "CBA United States" (V4, V54). So after C.1 the demo still pre-fills USD, now *because the bank's currency says so*.
- For a NGN bank, the admin sets `functional-currency` to NGN **before the first posting** (D2). That becomes runbook step §9.

## Decisions (recommendation first)

- **D1 — account currency vs product currency.**
  - **a (recommended): an account is always in its product's currency.** A different code in the request → `400 CURRENCY_MISMATCH`.
    - A product's amounts (minimum balance, overdraft limit, opening balance, withdrawal fee) are denominated in the product's currency, so an account in another currency applies them in the wrong unit (item 3).
    - Fineract does the same: a savings account takes its product's currency and has no override.
    - Foreign-currency (domiciliary) accounts are their own account class in the CBN Foreign Exchange Manual (4th ed. 2026, Memorandum 20, "Domiciliary Accounts"). Here that means a "Savings USD" product, which the bank creates once.
    - Existing rows stay as they are (no data rewrite); the demo override account keeps working.
    - CLAUDE.md's "tellers can override per account" line is changed to say this.
  - b: default from the product, keep the override. Fixes the default only; leaves the wrong-unit minimums.
- **D2 — changing `functional-currency`.**
  - **a (recommended): it must be a valid ISO 4217 code, and it is locked once any journal entry exists** → `409 FUNCTIONAL_CURRENCY_LOCKED`.
    - IAS 21 §35–37: a change of functional currency is applied prospectively, translating every item at the rate on the date of change. That is an accounting project with its own journals, not a settings edit.
    - Before the first posting (a new bank), it stays editable, so a NGN bank can set it.
  - b: validate the code only, keep it editable.

## PR C.1a — backend (branch `fix/c1-bank-currency-defaults`)

**Commit A — tests on today's code (the "before" evidence), each expected to fail:**
- Create a loan product, deposit product, FD, RD, share product, charge, teller session, placement and interbank position without a currency, with `functional-currency` = NGN. Today they get USD, or a 500.
- Collateral without a currency gets the loan's currency.
- Opening an account without a currency on a KES product gives a KES account; with a different code, 400.
- `PUT /configurations/{id}` for `functional-currency`: "NGA" → 400; any code once a journal exists → 409.

**Commit B — the fix:**
- **New `common.money.CurrencyCodes.require(String code, String field)`:** trims and upper-cases (`Locale.ROOT`). It checks `java.util.Currency.getInstance`, else `400 INVALID_CURRENCY`.
- **Every create path:** supplied code → `CurrencyCodes.require`; missing → `functionalCurrency.get()` (`accounting/FunctionalCurrency`). Applies to `ProductService` ×2, `ShareService`, `FixedDepositService`, `RecurringDepositService`, `ChargeService` (create), `TellerService.openSession`, `TreasuryService` ×2.
  - Collateral: missing → `LoanGlPosting.currency(loan)` (the exposure it secures).
  - Updates keep the stored currency when the request leaves it out.
- **`AccountService.openAccount`:** currency = `product.getCurrencyCode()`; a supplied different code → `400 CURRENCY_MISMATCH` (D1a).
  - `TenantService.getBaseCurrency` loses its only caller and is deleted, along with its USD fallback.
- **`SystemConfigService.updateConfig`, for `FunctionalCurrency.CONFIG_NAME` only (D2a):**
  - `CurrencyCodes.require`;
  - when the value changes and `journal_entries` has any row → `409 FUNCTIONAL_CURRENCY_LOCKED`;
  - disabling it is refused the same way.
  - Audited as today.
- **Remove the silent defaults:**
  - the 17 `= "USD"` entity initializers;
  - migration **V75** `ALTER COLUMN currency_code DROP DEFAULT` on the 25 columns.
  - A forgotten currency then fails NOT NULL in tests instead of becoming USD. Construction sites were checked: all set it (`Transaction.of`, cash transactions and charges copy their parent's).
  - Test SQL that inserts rows without `currency_code` gets one.
- **New read endpoint `GET /api/v1/configurations/functional-currency` → `{currencyCode}`** (ADMIN, TELLER). The full list stays ADMIN-only, and the teller screens need the value.
- `OpenApiConfig` description: "default: USD" → "default: the bank's functional currency".

**Docs:**
- `api-reference.html` + Postman: the new endpoint, `INVALID_CURRENCY`, `CURRENCY_MISMATCH` on account opening, `FUNCTIONAL_CURRENCY_LOCKED`.
- CLAUDE.md: Multi-Currency section, Account Module, gotcha "a currency default comes from `FunctionalCurrency`, never a literal".
- Runbook §9: set `functional-currency` before go-live.
- cba-log; OpenAPI snapshot regenerated.

## PR C.1b — web (branch `fix/c1-web-bank-currency`)

**Commit A:** request-body tests (`expectRequest`) for New loan product and New teller session, on today's screens.

**Commit B:**
- **New `core/currency/bank-currency.service.ts`:** `GET /configurations/functional-currency` once, `shareReplay(1)`. On failure it returns null, so the field stays empty and required rather than guessing.
- **Pre-fill from it:**
  - the 5 product forms, charges, journal entry, teller session, treasury placement/interbank, liquidity selector, interchange rate, scheme report;
  - `placeholder="USD"` → no example code.
  - The treasury currency lists keep their options, with the bank's currency first.
- **External payment:** currency = the chosen source account's currency; the backend already requires it to match.
- **Dispute:** currency = the disputed card's currency when known, else the bank's.
- **New account:** the currency field becomes read-only text showing the product's currency (D1a).
- **Dashboard:** no change here; C.2 replaces its USD formatting.
- Specs updated; visual fixtures add `configurations/functional-currency.json` (`NGN`, matching the loan fixtures). Screenshots change only where a pre-filled field shows.
- Colour/a11y lists unchanged.

## Next, each with its own plan

- **C.2 — dashboard per currency:** totals grouped by currency from the backend; each currency shown on its own line. Adding NGN to USD is meaningless without translation (IAS 21 §39 is for presenting statements, not an operations dashboard).
- **C.3 — Open Banking card currency:** card-service's balance returns the card's currency (linked account or wallet); the backend sends ISO alphabetic codes in OB balances and transactions.

## Verification

- **C.1a:**
  - Commit A's tests fail on today's code and pass after B.
  - `./mvnw clean verify -Pfull-integration` (Docker; coverage ≥ 70 %); `OpenApiSnapshotTest` regenerated and reviewed; `./mvnw -DskipTests compile spotbugs:check` clean.
  - V75 applied on a fresh database and on one with V74 data.
- **C.1b:** `ng test`, build, `tokens:check`, Eager check, visual suite in Docker (amd64); only changed screenshots are pre-filled fields, reviewed.
- **Browser, against the local stack:** with `functional-currency` = NGN, New loan product pre-fills NGN; opening an account on a KES product shows KES; changing the setting after a posting shows the 409 message.
- **Both PRs:** the docs gate grep; all 8 required checks green; merge only on "merge N".

## C.1a as built (cont. 122)

As planned, plus what building it found:
- **Product currency locked once used** (`409 PRODUCT_CURRENCY_IN_USE`) — without it an edit would undo D1a.
- **`functional-currency` can't be switched off** (`400 FUNCTIONAL_CURRENCY_REQUIRED`) — every default and FX valuation reads it.
- **FD / RD / share accounts never mapped `currency_code`** — the column's USD default filled every row. Mapped, set from the product; V75 corrects existing rows.
- **FD and RD products had never been creatable** — `updatedAt` null into a NOT NULL column (also on FD/RD accounts and deposit-account transactions). Fixed.
- **Collateral and guarantor create were a 500** — the lazy `loan` couldn't be serialised. `@JsonIgnore` (the web never read it).
- **Not fixed here:** FD / RD / share **accounts** still can't be created (`account_number` never set) and their endpoints return the raw entity with its `Customer`. Raised for its own item.

## C.1b as built (cont. 123)

As planned, with these differences:
- **Commit A's tests are New Charge Definition and New Placement**, not New loan product / New teller session: those two are in the visual suite with fixtures; the loan product and teller session pre-fill is checked in their unit specs.
- **No currency is ever guessed.** `BankCurrencyService` caches only a successful answer; on failure the field stays empty and the request leaves the code out, so the backend applies the bank's (C.1a). Charges and teller sessions had sent `|| 'USD'`.
- **A record's own currency wins:** external payment = the source account's (read-only), new account = the product's (read-only), an edited placement keeps its own (added to the list if missing).
- **Dispute:** the card model carries no currency, so it starts in the bank's, editable.
- **Liquidity** opens on the bank currency (else the first currency held) and loads nothing without one; `fmt` without a code prints a plain number.
- **Visual:** no screenshot changed (the fields sit in dialogs); settlement's known a11y findings renamed to the screen's new scope hash.
