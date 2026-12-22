# Deposit open items: WHT on savings interest, periodic interest payout, rate charts, instalment reminders

> **Status:** approved 2026-12-21 (all decisions as recommended — W1a–W5a, P1a–P3a, R1a–R2a, N1a–N2a, S1a). **W merged** (#400); **W-2 merged** (#401); **P merged** (#402); **P-2 merged** (#403); **R merged** (#404); **N in review**. User: "deal with all the open items recorded along the way", then option 1: "Do the 4 items now, building their screens with the shared building blocks; then resume at 3a-4."
> After approval: copy to `docs/plans/2026-12-21-deposit-open-items.md`, commit it with the first PR, add a README row. The same PR corrects the stale status lines in the two restyle plans: 3a-3b merged #375; the parent plan still says "3a-2 in review".

## Context

GL posting PR 3 left four items open:
- **WHT on savings interest:** plan `2026-12-21-gl-pr3-term-deposits.md`, "Raised, not in PR 3".
- **Periodic interest payout:** D2b in the same plan.
- **Rate charts:** same plan.
- **Instalment reminders:** 3e plan.

What the code does today (read 2026-12-21):

- **Savings interest is credited to the balance every night, gross, with no WHT.**
  - `InterestAccrualJob.accrualProcessor` adds `balance × rate / 36500` (4 dp) to the balance. It posts DR interest expense / CR savings control and writes an `INTEREST_CREDIT` transaction each night.
  - Manual `?command=postInterest` (`AccountService.postInterest`) credits one more day on demand.
  - The product's `interestPostingPeriodType` (MONTHLY/QUARTERLY/BIANNUAL/ANNUAL), `interestCompounding` and `daysInYearType` are stored and shown, but **read by no money code**.
  - Term deposits withhold 10% when interest is paid (`TermPayouts.withholdingTax`, config `withholding-tax-on-deposit-interest`, customer exemption, GL 2600). Savings interest is the same income under the same law and withholds nothing.
  - A daily credit can't carry WHT anyway: 10% of ₦0.0274 rounds to ₦0.00.
- **Term deposits pay interest only at maturity or pre-closure** (D2a). It accrues nightly to GL 2003 (`TermDepositService.accrueThrough`) and `TermPayouts.payInterest` pays it.
- **The booked rate is always the product's single `interestRate`:**
  - opening: `AccountService` lines 144 and 177;
  - renewal: `TermMaturityService`.
  - There is no rate by amount or term.
- **Nothing reminds a recurring-deposit customer.**
  - `notification_templates` (V22) has `{{placeholders}}`, but nothing renders or sends them. `POST /notifications/test` only writes a log row.
  - `NotificationEventListener` sends one hard-coded email (loan approved).
  - `SmsProvider` and `JavaMailSender` exist.
- **The web has no WHT exemption control.** `PUT /customers/{id}/withholding-tax-exemption` (3b) has no screen.

## Accounting and regulatory basis (cited before the recommendations)

- **Interest expense is recognised day by day, whenever it is paid.** IFRS 9 §4.2.1 (deposits at amortised cost) and Appendix A (effective interest).
  - Interest earned but not yet credited is a liability: interest payable (IAS 32 §11; IAS 1 §54(k)).
  - So accruing daily to GL 2003 and crediting the customer at period end is the standard treatment. It is how term deposits already work (3a).
- **WHT on deposit interest is deducted when the interest is paid or credited to the customer.** Deduction of Tax at Source (Withholding) Regulations 2024 (10% on interest); Nigeria Tax Administration Act 2025 s.51. Rate and exemption are the 3b settings (D4a).
  - **To confirm with the bank's tax adviser:** that the 2024 regulations' exemptions don't cover the bank's retail savings products. A NO answer is a setting, not code: a separate savings rate config, see W2.
  - **Rechecked 2026-12-21 against the new tax laws (user: "reconfirm this against the new tax laws in Nigeria"):**
    - Since 1 January 2026 (Nigeria Tax Act 2025 and Nigeria Tax Administration Act 2025), banks deduct **10 % withholding tax on interest on savings and fixed deposits**, naira and foreign currency, and remit it to the Nigeria Revenue Service. For individuals it is a **final tax**.
    - So savings interest is in scope, and W's assumption holds. The 2024 regulations' exemptions are for payments a bank collects from its own customers' funds (its interest and fees) and for small-company suppliers, not depositors' interest.
    - FGN bonds (incl. FGN Savings Bonds) stay exempt; they are not deposit accounts.
    - **Open point for the tax adviser:** whether the Act's ₦800,000 a year low-income exemption removes the deduction at source. Reports say banks deduct regardless, and they disagree on how the threshold applies. If it does remove it, an eligible customer is flagged exempt (`PUT /customers/{id}/withholding-tax-exemption`); the code needs no change.
    - Sources are news reports and advisers' commentary; the gazetted Act's text was not checked. Tribune Online "Banks enter 2nd month of implementing 10% withholding tax on savings account interest"; Legit.ng "Banks clarify 10% FX savings tax"; NRS Portal Guide "Withholding Tax in Nigeria: the 2026 guide"; Andersen and Aluko & Oyebode on the 2024 Regulations.
- **A pre-closed deposit's interest is revised to the penal rate.** IFRS 9 B5.4.6 (a contractual option exercised, so the estimate is revised; not a §5.4.3 modification), as in 3c. Interest already paid above the penal amount is recovered from the payout (W-P3).
- **Reminders are service messages about the customer's own product.** No marketing consent is needed: Nigeria Data Protection Act 2023 s.25(1)(b), contract performance. CBN Consumer Protection Regulations 2019 (timely information on obligations) supports sending them. They are logged with masked recipients (`NotificationLog.recipientRef`), never the full phone or email.

## Decisions (my recommendation first)

### Item 1: savings interest and WHT

- **W1. How savings interest is credited:**
  - **a (recommended): accrue nightly to GL 2003, credit at the end of each posting period from the product's `interestPostingPeriodType`, gross, then take WHT.**
    - Each night: `accounts.interest_accrued` += interest on that night's closing balance, on the product's `daysInYearType` (reuse `TermDepositService.unrounded`); DR 5002 / CR 2003.
    - Period end: credit the accrued amount rounded to the currency's minor unit (DR 2003 / CR deposit, `INTEREST_CREDIT`), then WHT (DR deposit / CR 2600, `WITHHOLDING_TAX`).
    - The rounding difference carries to the next period, so nothing is lost.
    - **Interest compounds at posting**, so `interestCompounding` follows the posting period. This is Fineract's behaviour when compounding ≥ posting. The product screen says so; the field stays for compatibility.
    - Visible change: balances stop growing every night and grow once a month (by default).
  - b: keep the nightly credit and withhold on the 4-dp amount. WHT rounds to zero, 2600 gets thousands of sub-kobo lines a night, and the product's posting period stays ignored.
- **W2. Which WHT setting:**
  - **a (recommended): the same `withholding-tax-on-deposit-interest` and customer exemption as term deposits.** Same law, one switch. Move `TermPayouts.withholdingTax` into a shared `account.interest.WithholdingTax` (same rounding, same exemption).
  - b: a separate `withholding-tax-on-savings-interest` config. Worth it only if tax advice says the rates differ; it can be added later as one row and one lookup.
- **W3. Interest owed when an account leaves ACTIVE:**
  - **a (recommended): credit and tax it before the account closes, and on demand.**
    - Close requires accrued interest to be posted first: `updateStatus(CLOSED)` posts it, after which the zero-balance rule applies as today.
    - `?command=postInterest` changes meaning from "one more day" to **"credit what has accrued so far"**, with WHT. The preview `GET /{id}/interest/calculate` returns accrued, WHT, net and next posting date.
    - A FROZEN or DORMANT account keeps accruing and is credited at period end; an account is never paid nothing it earned.
  - b: forfeit accrued interest on close. That takes the customer's money.
- **W4. Accounts that exist on deploy day:**
  - **a (recommended): accrual starts the night of deploy** (`interest_accrued_through` = deploy day). Interest already credited nightly stays as it is. No back-calculation (IAS 8: a change in the way an existing policy is applied, prospective).
  - The first period-end credit falls on the next period end.
  - Opening balances (DEPOSITS scope) reconcile 2003 = Σ term `interest_accrued` + Σ savings `interest_accrued`.
- **W5. Period ends:** **a (recommended): calendar period ends** (month end; quarter end Mar/Jun/Sep/Dec; half year Jun/Dec; year Dec), as banks do and Fineract does. They run inside the nightly job on that date. b: anniversary of the opening date, which gives a different date for every account and harder reconciliation.

### Item 2: periodic payout on term deposits

- **P1. Who chooses:**
  - **a (recommended): the product lists the payout frequencies it allows (AT_MATURITY always; MONTHLY, QUARTERLY optional); the account picks one at opening.**
  - A periodic choice needs an `interestPayoutAccountId`: the customer's own ACTIVE non-term account in the same currency. The check is `TermPayouts.targetRefusal`.
  - Fixed deposits only. A recurring deposit is still building up, so `400 PAYOUT_NOT_ALLOWED`.
  - b: the product fixes one frequency. Branches would then need one product per frequency.
- **P2. When, and to where:**
  - **a (recommended): on the anniversary of the start date** (start + k months, the RD date maths `RecurringDeposits` already has). The interest accrued since the last payout is paid DR 2003 / CR the payout account, then WHT is taken from the payout account (DR it / CR 2600).
  - `deposit_account_terms.interest_paid` tracks the total. At maturity only `interest_accrued − interest_paid` is left to pay.
  - The deposit balance stays equal to the principal, so a renewal renews the principal.
  - If the payout account can't take it (closed, frozen), the interest stays accrued and is paid with the next payout or at maturity. `fallbackReason` is audited, as in 3b.
  - b: calendar month end, which leaves a short first period and is less natural for a term deposit.
- **P3. Pre-closure after interest was paid out:**
  - **a (recommended): recover the excess from the payout.** The penal-rate interest is recomputed as today (3c). If more was already paid than the penal amount:
    1. Reverse the over-accrual (DR 2003 / CR 5002, as 3c).
    2. Recover the gross excess from the deposit (DR deposit / CR 2003).
    3. Give back the WHT withheld on that excess (DR 2600 / CR deposit).
    
    The customer loses exactly what they received above the penal amount, net of tax. Principal can therefore be reduced in this one case. The quote shows it as "interest already paid above the early-closure rate", and the 3c rule "principal always in full" gets this documented exception.
  - b: refuse pre-closure once any interest has been paid out. Simpler, but a customer with an emergency is locked in.

### Item 3: rate charts

- **R1. What a chart is:**
  - **a (recommended): Fineract's model.** A deposit product (FIXED_DEPOSIT or RECURRING_DEPOSIT) has charts, each with `effectiveFrom` (and optional `effectiveTo`).
  - A chart has slabs: a term band (from/to + DAYS/WEEKS/MONTHS/YEARS, compared by end date like `AccountApplicationRules.endOf`), an optional amount band (min/max), and an annual rate.
  - The rate booked at opening and at renewal is the slab of the chart in force on that date that matches the term and amount. For RD the amount is the instalment amount × number of instalments.
  - **No chart → the product's `interestRate`, as today.** A chart with no matching slab gives `400 RATE_NOT_AVAILABLE`. Overlapping slabs are refused when saving (`400 OVERLAPPING_SLABS`).
  - A new chart never changes a booked deposit.
  - b: amount bands only, or term bands only. Nigerian FD rate sheets vary by both.
- **R2. Seeing the rate before opening:** **a (recommended):** `GET /api/v1/deposit-products/{id}/rate?amount=&period=&periodType=&date=` returns the booked rate or the refusal. New Account shows it live. b: the rate appears only after opening.

### Item 4: instalment reminders

- **N1. What gets sent, when:**
  - **a (recommended):** a reminder N days before each recurring-deposit instalment falls due (product `instalmentReminderDays`, null = off, default 3 for the demo product), and one on the day after a missed instalment.
  - Both go by SMS and email from active `notification_templates` rows for `RD_INSTALMENT_DUE` and `RD_INSTALMENT_MISSED` (seeded).
  - The job runs **08:00 bank time**, not in the 23:55 CoB: a reminder sent at midnight is a complaint.
  - Instalment 1 is paid at activation, so reminders start with instalment 2.
  - b: in-app only. The staff feed never reaches the customer.
- **N2. Sending infrastructure:** **a (recommended): one `NotificationDispatchService`** that:
  - renders `{{placeholders}}` (values escaped, unknown placeholders refused when the template is saved);
  - resolves the customer's email or phone through `CustomerRepository` (decrypting PII);
  - sends through `JavaMailSender` / `SmsProvider`;
  - writes a `NotificationLog` (masked recipient, SENT / FAILED / SKIPPED-no-contact).
  
  A rerun sends nothing: `notification_log` gets a unique `dedup_key` (account + due date + kind + channel).
  The test endpoint then sends for real through the same path. Loan repayment reminders can reuse it later.
  b: a one-off sender inside the reminder job, which would need rebuilding for loans.

### Delivery

- **S1. Split and order:**
  - **a (recommended): 6 PRs.** The money changes (items 1 and 2) get the backend and the screen as separate PRs, as in 3a–3d; items 3 and 4 are smaller and ship as one PR each:
    1. **W:** savings interest per period + WHT (backend).
    2. **W-2:** screens.
    3. **P:** periodic payout (backend).
    4. **P-2:** screens.
    5. **R:** rate charts (backend + screen).
    6. **N:** reminders (backend + screen).
  - Order W → P: P reuses W's shared WHT class and period maths. R and N are independent.
  - b: one PR per item, backend and screen together, which makes the two money PRs about twice the size.

## Changes (with every "a")

### W — savings interest per period + WHT (backend)

- **V83:**
  - `accounts`: `interest_accrued NUMERIC(19,6) DEFAULT 0`, `interest_accrued_through DATE`, `interest_posted_through DATE`, all backfilled to deploy day (W4).
  - The WHT config is already seeded enabled at 10 (V79); only its description changes, from "term deposit interest" to "deposit interest (savings and term)".
- **NEW `account.interest.WithholdingTax`:** moved from `TermPayouts.withholdingTax`. `TermPayouts` delegates to it.
- **NEW `account.interest.SavingsInterestService`:**
  - `accrueThrough(account, date)`: idempotent like `TermDepositService.accrueThrough`; posts the delta with `postTermInterestAccrual` (rename to `postInterestAccrual`, same lines).
  - `postAccrued(account, date, reason)`: credit + WHT through the shared payout code, with `TermPayouts.payInterest` generalised to accept a savings account.
  - `isPeriodEnd(product, date)` (W5).
- **`InterestAccrualJob.interestAccrualStep`:** the processor/writer call `SavingsInterestService` and no longer credit the balance. On a period end each account is accrued, then posted.
- **`AccountService`:**
  - `postInterest` → `postAccrued` (W3).
  - `calculateInterest` returns `{accrued, withholdingTax, net, nextPostingDate}`.
  - `updateStatus(CLOSED)` posts accrued interest first.
  - `requireSavingsInterest` is unchanged.
- **`OpeningBalanceService` DEPOSITS:** 2003 includes savings accrued.
- **`AccountResponse`:** `interestAccrued`, `nextInterestPostingDate`.

### W-2 — screens

- **Account detail Interest tab:** "Accrued, not yet credited", next posting date, and the credit/WHT lines in the history (the `isCredit` map knows `WITHHOLDING_TAX` as a debit). Post Interest opens an `app-dialog` showing gross / WHT / net.
- **Customer detail:** a "Withholding tax exempt" control (Material slide toggle in an `app-dialog` with a confirmation, ADMIN only, `PUT /customers/{id}/withholding-tax-exemption`).
- **Deposit product detail:** the posting period is labelled "Interest credited", with a note that interest compounds when it is credited.
- Built only with `app-dialog`, Material fields and `money`.
- The visual suite gets the changed screens (commit A on unchanged code, then B).

### P — periodic payout (backend)

- **V84:**
  - `deposit_products.allowed_interest_payouts` (text[], default `{AT_MATURITY}`).
  - `deposit_account_terms`: `interest_payout` (default AT_MATURITY), `interest_payout_account_id`, `interest_paid`, `interest_paid_through`.
- **Opening and `changeMaturityInstruction`:** the payout choice is checked against the product (`400 PAYOUT_NOT_ALLOWED`, `400 INVALID_PAYOUT_ACCOUNT`).
- **NEW `account.term.TermInterestPayoutService`:**
  - step `termInterestPayoutStep` in `InterestAccrualJob`, after accrual;
  - one transaction per term;
  - due dates from the start date;
  - pays `interest_accrued − interest_paid`, then WHT, through `TermPayouts`;
  - falls back to "keep accrued" with an audit `fallbackReason`.
- **`TermMaturityService` and `TermPreclosureService`:** pay `interest_accrued − interest_paid`. Pre-closure recovers the excess (P3), and the quote gains `interestAlreadyPaid` and `recovered`.
- **As built (differences from the lines above):**
  - `allowed_interest_payouts` is `varchar[]`, not `text[]` — the same mapping as `customers.name_index` (Hibernate binds `String[]` as `varchar[]`).
  - One more column, `interest_tax_withheld`: the tax given back on pre-closure is what was taken less the tax the penal interest bears, exact to the minor unit, instead of recomputing 10 % of the recovered amount.
  - A payout pays in whole minor units (rounded down), like savings credits (W); the fraction waits for the next payout or maturity.
  - Payout journals are recorded against the deposit, not the payout account, so each deposit's 2003 reconciles on its own.
  - A deposit product update that leaves `allowedInterestPayouts` out keeps the product's choices (the web screen doesn't send it until P-2; 3d had the same trap with term rules).
  - The quote's field is named `interestRecovered`, plus `withholdingTaxRefunded`.

### P-2 — screens

- **New Account (FD):** a "Pay interest" select limited to the product's choices, plus a payout account select (the customer's own accounts in that currency).
- **Term card:** payout, last and next payout, interest paid so far.
- **Pre-close dialog:** shows the recovery line.
- **Product detail:** allowed payouts.

### R — rate charts (backend + screen)

- **V85:** `deposit_rate_charts` (product, effective_from, effective_to) and `deposit_rate_slabs` (chart, from/to period + type, min/max amount, rate).
- **CRUD:**
  - `GET/POST /deposit-products/{id}/rate-charts`;
  - `PUT/DELETE …/rate-charts/{chartId}`, replace-all slabs, ADMIN;
  - delete refused once a deposit booked from it (`409 RATE_CHART_IN_USE`, via a new `deposit_account_terms.rate_chart_id`).
- **NEW `product.RateChartService.rateFor(product, amount, period, type, date)`:** used at opening (both AccountService sites) and at renewal (`TermMaturityService`). Renewal with no matching slab → HOLD fallback, as 3b.
- **`GET /deposit-products/{id}/rate`:** see R2.
- **Web:**
  - product detail "Rate chart" tab: slabs in an `app-data-grid`, an edit `app-dialog` with Material fields, the effective date in `app-date-input`;
  - New Account: the live rate under the amount/term fields.
- **As built (differences from the lines above):**
  - A chart has a **name** and **one `termType`** for all its slabs; slabs are `termOver` < term ≤ `termUpTo` and `amountOver` < amount ≤ `amountUpTo` (null = no limit) — "over X, up to and including Y", so neighbouring bands share a boundary.
  - **Charts of one product can't overlap in time** (`400 OVERLAPPING_CHARTS`), besides overlapping slabs; also `INVALID_RATE_SLAB`, `INVALID_DATES`, `RATE_CHART_NOT_ALLOWED` (not a term product).
  - **A chart in use is frozen, not only undeletable:** bands, `termType` and `effectiveFrom` can't change (`409 RATE_CHART_IN_USE`); only the name and `effectiveTo` (today at the earliest). A booked rate must stay explainable from the chart it came from.
  - The web is a **Rate Charts card** on the product detail (the page has no tabs for term products), with the charts as picks and the selected chart's bands in the grid; the product detail route became lazy so AG Grid stays out of the list.
  - New Account quotes on `(change)`, not on every key: no debounce, so the frozen clock of the visual suite can't stall it.

### N — instalment reminders (backend + screen)

- **V86:**
  - `deposit_products.instalment_reminder_days`;
  - `notification_log.dedup_key` unique + `account_id`;
  - seed `RD_INSTALMENT_DUE` / `RD_INSTALMENT_MISSED` email + SMS templates.
- **NEW `notification.NotificationDispatchService`** (N2) and **`notification.TemplateRenderer`** (placeholder check on template save → `400 UNKNOWN_PLACEHOLDER`).
- **NEW `account.term.InstalmentReminderJob`:**
  - `@Scheduled(cron = "0 0 8 * * *", zone = "${app.bank.time-zone:Africa/Lagos}")` plus a manual run under `/api/v1/jobs`, added to `CobJobDefinition` as a non-nightly job;
  - due and missed instalments from `RecurringDeposits`.
- **`POST /notifications/test`** sends through the dispatch service.
- **Web:**
  - product detail "Reminder (days before)" field;
  - the Notifications admin History tab already lists the log.
- **As built (differences from the lines above):**
  - **The manual run is its own endpoint**, `POST /api/v1/notifications/instalment-reminders/run?date=` (ADMIN), not a `CobJobDefinition` entry: that enum is the nightly sequence (declaration order = run order), and this job runs at 08:00. The 08:00 run is `@Scheduled` with the bank's zone; `"-"` switches it off.
  - **Windows, so a day the job didn't run is caught up:** due = not fully paid and falling due today … today + N days; missed = missed in the last 3 days. The dedup key (account + due date + kind + channel) keeps it to one message per channel.
  - **A FAILED send keeps no dedup key** and is tried again on the next run while the instalment is in its window; SKIPPED (no email or phone on file) keeps it and isn't.
  - **One run at a time** through a session advisory lock held on a connection of its own while the messages are sent outside any transaction (two backend pods both fire at 08:00) — `409 REMINDERS_RUNNING`; the unique dedup index is the backstop.
  - **Frozen or dormant deposits aren't reminded** (they can't take a payment). `instalmentReminderDays` is `0` to switch off, left out = unchanged.
  - The test endpoint really sends now, with sample values; a failed send's `errorMessage` is the exception type only (the mail exception's text can hold the address).

## Verification (every PR)

- **Commit A** pins today's behaviour on main. W: savings interest credited nightly with no WHT, and `interestPostingPeriodType` ignored. Then commit B, the change.
- **New ITs over HTTP + Postgres:**
  - **W** `SavingsInterestIT`:
    - accrual to 2003, rerun no-op;
    - month-end credit with WHT to 2600, exemption honoured, rounding carry;
    - postInterest, close posts first;
    - trial balance balanced per currency.
  - **P** `TermInterestPayoutIT`:
    - monthly payouts on anniversaries, WHT;
    - maturity pays the remainder;
    - unreachable payout account falls back;
    - pre-closure recovery with hand-computed figures.
  - **R** `RateChartIT`:
    - slab lookup by term end date and amount;
    - overlap refused, no slab refused, no chart → product rate;
    - renewal uses the chart on the maturity date.
  - **N** `InstalmentReminderIT`:
    - due in 3 days → one SMS + one email logged;
    - rerun sends nothing;
    - no contact → SKIPPED;
    - missed → one MISSED;
    - `NoOpSmsProvider` and GreenMail or a mocked `JavaMailSender`.
- `CobJobsIT`, `TermDepositIT`, `TermMaturityIT`, `TermPreclosureIT`, `RecurringDepositIT` stay green.
- `./mvnw clean verify -Pfull-integration` (coverage ≥ 70%, SpotBugs); OpenAPI snapshot reviewed.
- **Web:**
  - `ng test`, lint (7/57), build, `check:change-detection`, colour ratchet (no new colours);
  - visual suite in Docker amd64: commit A baselines, B diffs reviewed;
  - request bodies `exact` on the money dialogs.
- **Docs gate:**
  - api-reference + Postman, then `node scripts/check-doc-copies.mjs --write`;
  - CLAUDE.md (Account module, GL section "No WHT on savings interest yet" removed, Notification module);
  - cba-log cont. 141+;
  - backlog 25 follow-ups closed.

## Not in these PRs

- Loan repayment reminders (they can reuse N's dispatch service).
- Push to the customer's phone: no customer app yet (Phase 3 Flutter).
- WHT remittance to the tax authority (clearing 2600): a payments/treasury item.
- Interest-rate tiers on savings balances (rate charts here are for term deposits).
