# GL posting PR 3e — recurring deposits on the deposit-account engine

> Status: approved 2026-12-21 with all recommendations (R1a–R6a). User: "go 3e". Part of the approved PR 3 plan `docs/plans/2026-12-21-gl-pr3-term-deposits.md` (D6a: a `RECURRING_DEPOSIT` account type with an instalment schedule; missed instalments tracked; no automatic penalty or closure). That plan gives 3e one line; this fills in the open choices. After approval: copy to `docs/plans/2026-12-21-gl-pr3e-recurring-deposits.md`, commit with the PR, add a README row (and fill 3d's: `#395 | e0a7272`).

## Context

A recurring deposit is a term deposit funded in regular instalments (for example ₦50,000 a month for 12 months) instead of once. The bank fixes the rate at opening, accrues interest on what has been paid in so far, and pays everything out at maturity or on pre-closure.

Today it can't be opened: there is no `RECURRING_DEPOSIT` account type, and since A.2 the old module answers `410 RECURRING_DEPOSIT_NOT_AVAILABLE`. 3a–3d built term deposits (`accounts` + `deposit_account_terms`, nightly accrual to GL 2003, maturity with WHT, pre-closure, screens) assuming money arrives **once**. 3e reuses all of that; the differences are:
- money comes in on a schedule, so the credit lock must let instalments in while still refusing withdrawals;
- interest is earned on each payment from the day it arrived, not on a fixed principal from the start date;
- the customer can miss an instalment, and staff need to see that.

Read from the code on 2026-12-21:
- There is one gate for money in, `AccountService.requireCreditUnrestricted`. It is called by `deposit` (counter and teller cash), by `PaymentService.transfer` on the destination (which also covers standing orders, through `StandingOrderExecutionJob`), and by `creditForSubledger` (loan disbursement, external-payment returns, prepaid unload, maturity payouts).
- Accrual: `TermDepositService.interestFor` = principal × booked rate × days since start, recomputed from the start date each night, so a rerun posts nothing.
- Maturity (`TermMaturityService`) and pre-closure (`TermPreclosureService`) already pay out `deposit.getBalance()`; only the interest calculation and renewals read `term.principal`.

## Decisions (recommendation first)

- **R1 — how instalments arrive.**
  - **a (recommended): two ways in.**
    1. A dedicated `?command=payInstalment {amount, fundingAccountId | tellerSessionId}`, reusing 3a's activation funding paths.
    2. The ordinary money-in paths: counter deposit, teller cash and transfers. Transfers include standing orders, which gives automatic monthly debits with no new scheduler.
    
    Each payment settles the oldest unpaid instalment first; anything beyond pays the next ones in advance. The total is capped at the whole schedule (`400 EXCEEDS_SCHEDULE`, naming what is left). Money out stays locked (`TERM_DEPOSIT_LOCKED`). Other money-in paths (loan disbursement, card or prepaid refunds) stay refused.
  - b: the command only. A customer who wants an automatic debit couldn't have one.
- **R2 — the schedule.**
  - **a (recommended):** the product sets the frequency (every N days, weeks or months) and the range for the instalment amount; the account fixes the amount at opening. Instalments fall due on the start date, then every period until maturity: due date = start + k × period while it is before maturity, which gives the count. The first instalment is paid at activation (3a's funding dialog). This is Fineract's model (`m_deposit_product_recurring_detail`, `m_mandatory_savings_schedule`).
  - b: the account chooses its own frequency.
- **R3 — missed instalments.**
  - **a (recommended): derived, never stored**, the same rule the loans use (CLAUDE.md, "Overdue is derived, never stored"). An instalment is missed when its due date is before today and it isn't fully paid. The response shows the missed count, the amount overdue and the next due date. Late payments are accepted and settle the oldest missed instalment first. No penalty and no closure (D6a). Nothing is added to CoB.
  - b: a CoB job flags missed instalments. That is a stored status that goes stale when a late payment arrives.
- **R4 — interest.**
  - **a (recommended): on each payment from the day it arrived.**
    - Each payment is recorded as a contribution (`term_deposit_contributions`: term, paid on, amount).
    - Interest = Σ amount × booked rate × days since paid ÷ days in the year, on the same basis code as 3a's `interestFor`.
    - It is recomputed from the start each night, so a rerun stays a no-op.
    - The same formula at the penal rate gives the 3c pre-closure quote.
    - `term.principal` becomes the sum paid in.
    - Accounting: still a liability at amortised cost (IFRS 9 §4.2.1). Interest is an expense of each day the money is held (Appendix A, effective interest), DR 5002 / CR 2003, as in 3a.
  - b: interest on the scheduled amount, which pays interest on money never received.
- **R5 — maturity instructions.**
  - **a (recommended): HOLD and TRANSFER_TO_SAVINGS only.** Opening with a RENEW instruction is refused (`400 MATURITY_INSTRUCTION_NOT_ALLOWED`). Renewing a recurring deposit means a new schedule and a new standing arrangement; the customer opens a new deposit instead. Maturity happens on its date whatever was missed, paying what was saved plus interest (Fineract does the same).
  - b: allow renewal into a fixed deposit of the matured amount.
- **R6 — split.**
  - **a (recommended): 3e = backend; 3e-2 = screens** (product Recurring section, instalment amount at opening, a Schedule tab with missed instalments, a Pay instalment dialog, visual fixture). Same reasoning as 3a–3c then 3d: a money PR reviewed on its own, and a screen PR checked against a finished API.
  - b: one PR (the old plan line), about twice the size of 3d.

## Changes (3e, backend; with R1a–R6a)

- **Types:** `AccountType.RECURRING_DEPOSIT` (number code `RCD`), allowed on deposit products. `Account.isTermDeposit()` is true for it (the `term_deposit` flag), so the lock, dormancy skip, accrual step, maturity job and pre-closure all pick it up unchanged.
- **V81:**
  - deposit products: `recurring_frequency`, `recurring_frequency_type` (DAYS / WEEKS / MONTHS, `LockInFrequencyType`). `min/max_deposit_amount` is the instalment range for RECURRING_DEPOSIT products.
  - `deposit_account_terms`: `instalment_amount`.
  - NEW `term_deposit_contributions` (id, term_id, paid_on, amount, transaction_id, created_at, version, tenant_id).
  - A demo RD product linked to GL 2002.
- **Opening** (`AccountService.openAccount`): a RECURRING_DEPOSIT account needs `instalmentAmount` within the product's range, a term within its range and an instruction (R5); the booked rate is copied. Reuse `AccountApplicationRules.requireAmountWithin` / `requireTermWithin` / `endOf` and `requireMaturityInstruction`.
- **Activation:** 3a's `TermDepositService.activate` moves exactly the instalment amount and records contribution 1.
- **`TermDepositService`:**
  - `payInstalment(accountId, {amount, fundingAccountId | tellerSessionId})` — the same funding code as activation (`debitForSubledger` or `TellerService.recordTermDepositCash`, `requireCashier`).
  - `recordContribution(term, amount, transaction)` — the cap check and `principal += amount`.
  - Schedule view: `GET /accounts/{id}/term/schedule` → each instalment with due date, amount, paid and status PAID / PARTLY_PAID / MISSED / DUE / UPCOMING (derived).
- **Lock** (`AccountService`):
  - `requireCreditUnrestricted` lets a running RECURRING_DEPOSIT through for `deposit` and `PaymentService.transfer` only. Those two call `recordContribution` after the credit, in the same transaction.
  - `creditForSubledger` still refuses it (new `TERM_DEPOSIT_LOCKED` message: "takes instalments only").
  - Debits are unchanged.
- **Interest:** `TermDepositService.interestFor` sums contributions when the term has any; a fixed deposit without contribution rows keeps today's formula (no migration of 3a terms). `TermPreclosureService` and `TermMaturityService` are unchanged apart from refusing RENEW for RD (`renewalRefusal`).
- **Response:** `AccountResponse.Term` gains `instalmentAmount`, `frequency`, `instalmentsTotal`, `instalmentsPaid`, `instalmentsMissed`, `amountOverdue`, `nextDueDate`, `totalPaidIn`. `TransactionType.RECURRING_DEPOSIT_INSTALMENT` for the command; a counter or transfer credit keeps its own type.
- **GL:** unchanged. The instalment posts like 3a's funding (DR source / CR the product's deposit GL, 2002 for the demo product). To confirm with finance (not a blocker): whether CBN returns report recurring deposits as time deposits (2002) or savings. The product's GL link makes it a setting either way.

## Tests

- **Commit A:** `RecurringDepositIT.cannotOpen` — `POST /accounts` with `accountType RECURRING_DEPOSIT` → 400 today (passes on main).
- **Commit B,** over HTTP + Postgres:
  - open within the ranges; refused outside them and with a RENEW instruction;
  - activate pays instalment 1;
  - payInstalment from the own account and from a till;
  - a counter deposit and a standing-order transfer count as instalments; a withdrawal is `TERM_DEPOSIT_LOCKED`;
  - overpaying past the schedule → `EXCEEDS_SCHEDULE`;
  - a missed instalment shows in the response and schedule (clock moved with `BankTime.useClock`), and a late payment clears it;
  - accrual per contribution (hand-computed figures), rerun no-op, DR 5002 / CR 2003;
  - pre-closure quote equals payout;
  - maturity under HOLD and TRANSFER with WHT to 2600;
  - trial balance balanced per currency.
- `TermDepositServiceTest` for the schedule maths (month ends: start 31 Jan monthly → 28/29 Feb, 31 Mar; `endOf`).
- `CobJobsIT`, `TermDepositIT`, `TermMaturityIT`, `TermPreclosureIT` unchanged and green.
- `./mvnw clean verify -Pfull-integration` (coverage ≥ 70 %, SpotBugs), OpenAPI snapshot reviewed.

## Docs

- api-reference + Postman (+ docs-site copies): account type, opening fields, `payInstalment`, schedule endpoint, term block, product frequency fields.
- CLAUDE.md: backend row, Account module, modules 19/20 (point at 3f).
- cba-log cont. 137, backlog item 25 progress, plans README.

## Raised, not in 3e

- 3e-2 screens (R6a), then 3f drops the old FD/RD module.
- Reminders before an instalment falls due (notification module) — later.
