# GL posting PR 3 — term deposits on the deposit-account engine (backlog item 25)

> Status: approved 2026-12-21 with all recommendations (D1a–D6a). User: "merge 390 and plan PR 3". Follows A.2 (#383, decision D3a: the bank's term deposit is an `accounts` row of type FIXED_DEPOSIT on a deposit product, with the term beside it — Apache Fineract's design).
> Six PRs in order, each after the previous merge. After approval: copy to `docs/plans/2026-12-21-gl-pr3-term-deposits.md`, commit with PR 3a, add the row to `docs/plans/README.md`.
> Research notes (sources quoted, each claim marked verified/inferred): `docs/research/2026-12-21-term-deposits.md`.

## Context

A FIXED_DEPOSIT deposit account today is a savings account with another label. Read from the code on 2026-12-21:
- **No term, maturity date or booked rate** on the account or the product. Interest reads `product.interestRate` live (`AccountService`), so a product rate change silently reprices every open deposit.
- **Interest is credited to the balance every night** (`cob/InterestAccrualJob` reads every ACTIVE account; DR 5002 / CR 2001 via `AccountGlPosting.postInterestCredit`). A term deposit pays at maturity; until then the bank owes accrued interest, it hasn't paid it.
- **Money can leave before maturity:** withdrawals follow the savings rules, and `PaymentService.transfer` checks only ACTIVE — **it skips the lock-in check entirely** (a defect for every product with lock-in, not only deposits).
- **An untouched deposit goes DORMANT** (`AccountRepository.findDormancyCandidateIds` has no type filter) — every term deposit is untouched by design.
- **No withholding tax anywhere.** `system.TaxComponent` / `TaxGroup` exist but nothing uses them.
- **No time-deposit GL**: deposits sit in 2001 Customer Deposits, so CBN returns can't separate time deposits.
- The old module (`com.cba.deposit` FixedDeposit*/RecurringDeposit*) holds no rows (no migration ever inserted one) and takes no new applications since A.2.

Outcome: a term deposit that is funded once, earns interest at a rate fixed when it opens, accrues that interest daily as a liability, cannot be touched until maturity except by pre-closure at a reduced rate, pays out net of withholding tax at maturity according to the customer's instruction, and posts every step to the GL. Then recurring deposits, then the old module goes.

## Accounting basis (cited before recommending — research notes have the quotes)

- **Measurement:** financial liability at amortised cost — IFRS 9 §4.2.1; amortised cost and the effective interest method — IFRS 9 Appendix A. Interest is an expense of every day the deposit is held, whether paid then or at maturity → **accrue daily** (DR 5002 Interest Expense / CR interest payable), credit the customer only at maturity.
- **Pre-closure at a lower rate:** the customer exercises a right the contract gives them — not a modification (§5.4.3) but a revised cash-flow estimate: **IFRS 9 B5.4.6** — carrying amount recalculated, the adjustment to P&L. In the ledger: reverse the over-accrued interest (DR payable / CR 5002), pay principal + interest at the penal rate.
- **Penalty never touches principal:** no CBN rule found that says so (2017 Guide to Charges: "Term Deposit Accounts — Negotiable"; the 2020 Guide and the **21 Apr 2026 Exposure Draft** could not be read in full) — it is market practice (bank tariffs forfeit up to 100 % of the interest) and Fineract's design (rate reduced, floored at zero). Disclosure of tenor and early-termination penalty: CBN Consumer Protection Regulations 2019.
- **Withholding tax:** 10 % on interest — Deduction of Tax at Source (Withholding) Regulations 2024; from 1 Jan 2026 Nigeria Tax Act 2025 / Nigeria Tax Administration Act 2025 s.51 — **foreign-currency deposit interest is now taxed too**. Deducted when interest is credited or paid, not on accrual; remitted by the 21st of the next month.
- **CBN returns:** time deposits are reported apart from demand and savings deposits (monthly Statement of Assets and Liabilities; liquidity monitoring needs each deposit's residual maturity) → a time-deposit GL mapped by product.
- **To confirm with compliance (not blockers):** which Guide to Charges edition is in force; whether WHT on deposit interest is final for resident individuals (the system deducts 10 % either way); whether CBN's LCR guidelines copy Basel LCR40.16–17 (an interest-only penalty makes a retail deposit count as breakable — treasury reporting, not posting).

## Decisions (recommendation first)

- **D1 — maturity instructions:** **a: all four (recommended)** — `HOLD` (money stays in the account, now withdrawable), `TRANSFER_TO_SAVINGS` (principal + net interest to a named account of the same customer and currency; the deposit account closes), `RENEW_PRINCIPAL` (same term again; net interest to a named account, else held), `RENEW_PRINCIPAL_AND_INTEREST` (net interest added to the principal). Fineract's `DepositAccountOnClosureType` has exactly these four; Nigerian banks offer "rollover principal / rollover principal and interest / liquidate". A renewal books the **product's rate on the maturity date** and is refused (→ HOLD) if the product is inactive. Set at opening, changeable until the day before maturity. · b: HOLD and TRANSFER only — renewals by hand, which is where rollover errors happen.
- **D2 — interest payout:** **a: at maturity only (recommended)** — the common Nigerian fixed deposit and the only one the old module described. Periodic payout raised for later. · b: build periodic payout now.
- **D3 — pre-closure:** **a: allowed; penalty = the product's pre-closure rate reduction (percentage points) off the booked rate, floored at 0, for the days actually held; principal always paid in full (recommended).** Product lock-in, if set, refuses pre-closure inside it (`ACCOUNT_IN_LOCKIN_PERIOD`); active holds (a lien for a loan) refuse it (`ACCOUNT_HAS_ACTIVE_HOLDS`); WHT on the interest actually paid. · b: also a flat fee — nothing supports charging principal, and a fee on top of a forfeited rate is a disclosure risk.
- **D4 — withholding tax:** **a: deducted when interest is credited (maturity, pre-closure), rate from configuration (`withholding-tax-on-deposit-interest`, default 10), to a WHT payable GL; a per-customer exemption flag (recommended)** — a law change is a setting, not a release. · b: leave it out — every payout would be wrong from day one.
- **D5 — funding:** **a: funded once, at activation (recommended).** Opening records principal and term; `?command=activate` takes `{fundingAccountId}` (the customer's own account, same currency) or `{tellerSessionId}` (cash), moves exactly the principal and starts the term that day. After activation no deposits, withdrawals or transfers (`TERM_DEPOSIT_LOCKED`); only pre-closure and maturity move money (Fineract does the same). · b: activate empty and wait for a deposit — the start date becomes ambiguous and partial funding has to be handled.
- **D6 — recurring deposits:** **a: a `RECURRING_DEPOSIT` account type with an instalment schedule; a missed instalment is tracked (count, amount overdue), no automatic penalty or closure (recommended — Fineract core does exactly this; a penalty would need its own disclosed charge).** · b: drop recurring deposits.

## The six PRs

**3a — the term exists and money stays put** (`feat/pr3a-term-deposit-term`)
- V77: deposit-product term columns (FIXED_DEPOSIT products): `min/max_deposit_term` + type, `min/max_deposit_amount`, `pre_closure_rate_reduction`. NEW `deposit_account_terms` keyed by `account_id`: principal, booked rate, term + type, start / maturity date, maturity instruction + target account, interest accrued, status `ACTIVE / MATURED / PRE_CLOSED / RENEWED`, renewal count. GL 2002 Time Deposits, 2003 Interest Payable on Deposits, 2600 Withholding Tax Payable; activities `LIABILITY_TIME_DEPOSITS`, `LIABILITY_INTEREST_PAYABLE`, `LIABILITY_WITHHOLDING_TAX`; demo FD products linked to 2002 and given 12-month terms.
- Opening (`AccountService.openAccount`): a FIXED_DEPOSIT account requires `depositAmount`, `term`, `termType` within the product's range (`deposit.AccountApplicationRules.requireAmountWithin` / `requireTermWithin`) and a maturity instruction; the request's account type must equal the product's (`400 ACCOUNT_TYPE_MISMATCH` — taken from the request today); booked rate copied from the product.
- Activation with funding (D5) in one transaction: `debitForSubledger` on the source (or `TellerService` cash) + `creditForSubledger`, posted by `AccountGlPosting`; start and maturity date (`endOf`).
- Locked while ACTIVE: deposit, withdraw, transfer in/out and teller cash → `TERM_DEPOSIT_LOCKED`; holds still allowed.
- `PaymentService.transfer` gets the lock-in check withdrawals already have (`AccountService.checkDebitAllowed`) — the defect for every product with lock-in, fixed here because the term lock depends on it.
- Daily accrual (`InterestAccrualJob`): term-deposit accounts skip the savings path and accrue principal × booked rate / days-in-year (product `daysInYearType`), DR 5002 / CR 2003, into `interest_accrued`; foreign currency through `AccountGlPosting.addProfitOrLoss` (IAS 21 §21).
- Dormancy skips accounts with an ACTIVE term.
- FIXED_DEPOSIT accounts without a term (none in production) keep working as today, shown as "no term".
- `GET /api/v1/accounts/{id}` gains a `term` block.

**3b — maturity** (`feat/pr3b-term-deposit-maturity`)
- NEW CoB job `termDepositMaturityJob` after interest accrual (`CobJobDefinition`, `*BatchJob` bean, `@StepScope` businessDate; `CobJobsIT` lists updated).
- For each term maturing on the business date: accrue to maturity; credit interest DR 2003 / CR deposit, WHT DR deposit / CR 2600 (D4); apply the instruction (D1) — HOLD unlocks; TRANSFER moves everything with `postTransfer` and closes the account; RENEW starts a new term row on the same account at today's product rate (interest added or transferred out).
- One transaction per deposit; rerun = no-op (status check); a failed renewal falls back to HOLD and is logged.
- `PUT /accounts/{id}/term/maturity-instruction` (until the day before maturity). Transaction types `TERM_INTEREST_CREDIT`, `WITHHOLDING_TAX`, `MATURITY_TRANSFER`.

**3c — pre-closure** (`feat/pr3c-term-deposit-preclosure`)
- `GET /accounts/{id}/term/preclosure-quote?date=` → `{interestAtBookedRate, penalRate, interestPaid, reversal, withholdingTax, payout}`.
- `POST /accounts/{id}?command=prematureClose {targetAccountId?, reason}` (D3): reverse over-accrual DR 2003 / CR 5002 (B5.4.6); pay penal interest DR 2003 / CR deposit; WHT to 2600; pay out to the target account or hold; term PRE_CLOSED. Reason through `DecisionReasonService` (audit gets `reasonId`).

**3d — screens** (`feat/pr3d-term-deposit-screens`)
- Deposit product detail: a Term section for FIXED_DEPOSIT products. New account: deposit amount, term, maturity instruction; funding choice at activation. Account detail: Term card (booked rate, start, maturity, accrued interest, instruction + Change), Pre-close (quote → confirm `app-dialog`), maturity in the header.
- New pieces on the shared building blocks (Material fields, `app-date-input`, `app-dialog`, `money` pipe); visual suite gets a term-deposit fixture, request bodies checked exactly (money screen).

**3e — recurring deposits** (`feat/pr3e-recurring-deposits`, D6)
- `RECURRING_DEPOSIT` account and product type (instalment amount, frequency); schedule table; each instalment a deposit (scheduled amount, plus catch-up of missed ones); missed instalments tracked by CoB; accrual day-weighted from each instalment's date; same maturity and pre-closure; screens.

**3f — the old module goes** (`chore/pr3f-remove-fd-rd-module`)
- Drop the four controllers, services, entities, `deposit_account_transactions`, the `fixed_deposit_*` / `recurring_deposit_*` tables (the migration refuses to drop a non-empty one), `ReferenceKind.FIXED_DEPOSIT/RECURRING_DEPOSIT` and their sequences, `CustomerAccess.isFixedDepositOwner/isRecurringDepositOwner`, the two web product screens and sidebar entries.
- api-reference, Postman (docs, docs-site and partner-docs copies), CLAUDE.md modules 19/20 rewritten.

## Reuse (found in the code)

- `deposit.AccountApplicationRules.requireAmountWithin` / `requireTermWithin` / `endOf` (terms compared by end date).
- `AccountService.debitForSubledger` / `creditForSubledger` (`Propagation.MANDATORY`, caller posts the journal); `AccountGlPosting.postTransfer`, `postInterestCredit`, `addProfitOrLoss`, `balanceChangeLines`; `GlAccountingService.activityAccount`.
- `TellerService` cash path (as loan cash uses); `BankTime.today()`; `CobJobDefinition` + `CobRunner` (`InterestAccrualJob` as template); `DecisionReasonService.record`.

## Raised, not in PR 3

- **WHT on savings interest:** savings interest is credited nightly with no WHT — the same law; its own item after 3b, reusing the WHT posting.
- **Periodic interest payout** (D2b) and **rate charts** (rate by amount or tenor band, as in Fineract) — later.

## Verification (each PR)

- Commit A pins today's behaviour, commit B flips it (3a's commit A: an FD account is credited interest nightly and can be transferred out of).
- An IT over HTTP + Postgres per PR — 3a: open → activate funded → locked → nightly accrual DR 5002 / CR 2003; 3b: maturity under each instruction, WHT to 2600, rerun no-op, trial balance balanced per currency; 3c: quote equals payout, over-accrual reversed, principal intact; 3e: missed instalment tracked.
- `./mvnw clean verify -Pfull-integration` (coverage ≥ 70 %, SpotBugs), snapshot reviewed; 3d: web unit tests and the visual suite in Docker (amd64).
- Docs gate, all 8 required checks green, merge only on "merge N".
