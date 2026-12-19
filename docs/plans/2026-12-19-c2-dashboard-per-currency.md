> Status: approved 2026-12-19 ("go C.2"; D1a, D2a — the recommended options); built cont. 124 — see "As built" at the end. Body below copied verbatim from the plan-mode file.

# C.2 — the dashboard shows each currency separately, never one mixed total

> Status: draft 2026-12-19. User: "go C.2". Follows C.1 (#376 backend, #377 web).
> After approval: copy to `docs/plans/2026-12-19-c2-dashboard-per-currency.md`, commit with the PR.

## Context

C.1 made every new record start in the bank's own currency. The dashboard still **adds amounts in different currencies into one number and prints it as dollars.** Read from the code on 2026-12-19:

- **Backend, `common/DashboardController`.** Every money figure is summed across currencies:
  - `depositBalance` (`AccountRepository.sumAllActiveBalances`);
  - balance per account type (`countAndSumByType`) and the average balance (`avgActiveBalance`);
  - amount due, amount collected and overdue balance (`LoanRepaymentScheduleRepository.sumDueBetween`, `sumCollectedBetween`, `sumOverdueBalance`).
  - The collection rate is then collected ÷ due across currencies.
  - With NGN 4.8bn and USD 2m on the books, the KPI says "$4,827,600,000".
- **Web, `features/operations/dashboard`:**
  - `fmt()` formats every amount as USD;
  - recent transactions use `currency:'USD'`, although the API already sends each transaction's `currencyCode`.
- **The same screen has two indicators that measure nothing.** "Total Customers" shows a ↑ trend arrow with "vs last month", and "Deposit Balance" shows a ↑ arrow. No month-over-month figure exists anywhere.

**Why it matters.** A sum of naira and dollars is not an amount in any currency. IAS 21 §21 and §39 allow adding foreign-currency amounts only after translating each at a rate. A collection rate over mixed currencies weights each currency by its face value: one late USD loan barely moves it, one late NGN loan swamps it.

**Counts stay as they are.** Customer, account, loan and instalment counts, and the loan-ageing percentages, are counts. They don't depend on currency.

## Decisions (recommendation first)

- **D1 — the totals.**
  - **a (recommended): one line per currency, the bank's currency (`functional-currency`) first, then alphabetical. No converted grand total.**
    - It is exact and needs no rates.
    - The translated total already lives where it belongs: the GL, revalued nightly at the closing rate (`FxRevaluationService`, IAS 21 §23).
    - A dashboard total at "today's active rate" would be a third number disagreeing with both. Rates are admin-entered with no history, and a missing rate would hide a currency.
  - b: lines per currency plus "≈ total in the bank's currency at today's rates", omitted when a rate is missing.
- **D2 — the collection rate.**
  - **a (recommended): per currency, amount collected ÷ amount due in that currency; the headline is the bank's currency.**
    - Within one currency it is exactly today's formula, so the number keeps its meaning.
    - Credit-quality measures are amount-based: PAR, and the CBN Prudential Guidelines classify by amount outstanding.
  - b: one headline rate by instalment count (paid ÷ due) for all currencies. It is currency-free, but weights a ₦5,000 instalment the same as a ₦5m one.

## The change (one PR, branch `fix/c2-dashboard-per-currency`)

The response shape changes, and the web is its only consumer. So backend and web ship together.

**Commit A — before.**
- New `DashboardIT`: one NGN and one USD account, and a loan in each currency with an instalment due this month.
- It pins today's behaviour (passes on the old code): `depositBalance` = NGN + USD added, one mixed `amountDueThisMonth`.
- Visual suite unchanged.

**Commit B — the fix.**

*Backend:*
- **Repositories group by currency.**
  - `AccountRepository`: `sumActiveBalancesByCurrency` and `countAndSumByTypeAndCurrency`, grouped by `a.currencyCode`. The average is computed from count and sum per currency.
  - `LoanRepaymentScheduleRepository`: the three sums are grouped by `s.loan.product.currencyCode`. A loan's currency is its product's (CLAUDE.md, Loan Module).
- **`DashboardController` response records:**
  - KPI: `depositBalance` → **`depositBalances: [{currencyCode, amount, accounts}]`**.
  - Deposits: the per-type counts stay. The money moves to **`balances: [{currencyCode, savings, checking, fixedDeposit, average, accounts}]`**.
  - Repayments: the instalment counts stay. Money moves to **`amounts: [{currencyCode, amountDue, amountCollected, collectionRate, overdueBalance}]`**.
  - The old mixed fields are removed (D1a, D2a).
- **Ordering:** sorted with `FunctionalCurrency.get()` first, then alphabetical (`accounting/FunctionalCurrency.java`).
- Commit A's IT now asserts one line per currency with the exact amounts.

*Web (`features/operations/dashboard`):*
- `dashboard.service.ts`: new interfaces matching the records. Each fallback returns empty lists, never a zero in USD.
- **Formatting:** `fmt()` and its USD formatter are removed. Amounts use the shared **`money` pipe** (`shared/ui/money`, `NGN 4,825,600,000`) with digits `'1.0-0'`.
- **Recent transactions:** `money:txn.currencyCode`. `currencyCode` is added to `RecentTransaction`.
- **KPI "Deposit Balance":**
  - the value is the bank currency's line;
  - the subtitle lists the others ("Also USD 2,000,000 · KES 3,100,000");
  - "—" when there are no balances.
- **Deposit and Repayment cards:** one row per currency, under the per-type counts and the instalment counts. The collection-rate bar shows the first line (the bank's currency); each currency's rate is printed on its row.
- **Trend indicators:** the two fake ↑ arrows become `trend="neutral"`, and "vs last month" goes. The Deposit card subtitle "current month" becomes "Active accounts by type", which is what it shows.
- **Fixtures:**
  - `dashboard.json`, `analytics/deposits.json` and `analytics/repayments.json` are rewritten in the new shape: NGN first, plus one USD line.
  - `transactions` fixtures carry `currencyCode`.
  - The dashboard screenshots (v1 + v2) change and are reviewed. A11y known entries for the dashboard are renamed if the scope hash moves (same check as #377).
- **Specs:** `dashboard.spec.ts` and `dashboard.service.spec.ts` updated, with new cases for the ordering, the "Also …" subtitle and no-balances.

*Docs:*
- `api-reference.html` dashboard section and Full API Matrix, and the Postman dashboard requests: the new shapes, noted as a breaking change.
- CLAUDE.md: the Business Intelligence row and a gotcha, "never add amounts across currencies; group by `currencyCode`".
- cba-log entry; OpenAPI snapshot regenerated.

## Found, not in C.2 (raised for its own item)

**Z.1 — the backend's "today" is UTC, not Lagos.**
- The backend has 90 `LocalDate.now()` calls, and the JVM runs on the server's zone (UTC in containers).
- Before 01:00 Lagos time the dashboard's "today's transactions" and month windows are a day behind. #375 fixed the same thing in the web.
- This needs one bank business zone, not a per-screen patch. Proposed after C.3, with its own plan.

## Verification

- Commit A: `DashboardIT` passes on the old code, showing the mixed sum. After B it asserts per-currency lines, fails if the sum is reintroduced, and passes.
- `./mvnw clean verify -Pfull-integration` (coverage ≥ 70 %). `spotbugs:check` clean. `OpenApiSnapshotTest` regenerated and its diff reviewed.
- Web checks:
  - `ng test`, production build, `check:change-detection`, `tokens:check`, `test:scripts`; lint not above 7 errors.
  - Visual suite in Docker (amd64). Only the dashboard screenshots change; read the PNGs.
- Browser check on the local stack: with an NGN and a USD account, the KPI reads `NGN …` with "Also USD …", and no `$` appears on the dashboard.
- Gate grep and docs. All 8 required checks green; merge only on "merge N".

## As built (cont. 124)

As planned, with these differences, all found by reading the screenshots or the checks:
- **KPI:** the code is in the title ("Deposits · NGN") and the value is the number. "NGN 4,825,600,000" wrapped onto two lines.
- **Deposit table** is account types × currencies (one column per currency). Currencies × types cut off the average column at 1440 px. Both tables scroll in a keyboard-reachable region past 2–4 currencies.
- **Contrast:** the new subtitle and table headers were below 4.5:1 in `text-muted`. The KPI footer and the dashboard's table headers moved to `text-secondary`, which also cleared 10 existing findings (v1 known 799 → 789).
- **Also fixed:** the quarter chip read "QQ 2026".
- **Rounding:** repayment amounts and the average are rounded to each currency's own digits, not a flat 2.
