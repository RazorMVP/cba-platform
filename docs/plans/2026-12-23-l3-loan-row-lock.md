# L.3 — One writer at a time on a loan: lock the loan row on every money path; version the schedule rows

> Status: approved 2026-12-23 (every recommendation accepted, L3-1a, L3-2a). User: "1. go fix the Loan @Version, 2. then 17 Dependabot alerts on main, 3. CBN fee caps … configurable". This plan is item 1.
> After approval: copy to `docs/plans/2026-12-23-l3-loan-row-lock.md`, add a README row, commit with the PR. Branch `l3-loan-lock`, worktree `CoreBanking-worktrees/l3`, off main `3829c67`.

## Context

- **Correction first: `Loan` already has `@Version`.** It extends `common.audit.AuditableEntity`, whose `version` column is `@Version`. My note in G1b/L.1/L.2 ("`Loan` has no `@Version`") was wrong.
- **The real gap is the repayment schedule:**
  - `LoanRepaymentSchedule` (`loan_repayment_schedule`) has **no version**.
  - `LoanService` money paths load the loan with plain `findById`, with **no row lock**. Only L.1's `ScheduleRounding` uses `findByIdForUpdate`.
  - The loan's own version protects a write only when it changes a **`loans` column**. A repayment that pays only interest or fees changes no `loans` column (the outstanding principal is unchanged).
- **What can go wrong:** two such repayments at once (a counter payment and a collection sheet, or two tellers) both read instalment interest paid = 0. Accounts are locked, so both debit the borrower in turn and both journals post, but the second schedule write **overwrites** the first.
  - Result: the borrower paid twice and the schedule shows one payment. GL 1101 no longer matches the schedule, and the instalment stays overdue.
  - The nightly accrual (`interest_accrued`) racing a repayment (`interest_paid`) on the same row loses an update in the same way. Hibernate writes every column of a dirty row.
- **Intended outcome:** on any one loan, money and schedule changes happen one at a time, and no update is ever silently lost.

## Basis

- CLAUDE.md, Transaction Conventions: "Money transfers: always lock both accounts with `SELECT FOR UPDATE` before modifying balances." A loan is a balance too.
- IAS 1 §15 (faithful presentation) / IFRS 9 §5.4.1: the receivable and the schedule must agree. A lost update makes 1101 differ from what the schedule says is owed.

## Decisions (my recommendation first)

### L3-1. Serialise writers on a loan
- **a (recommended): lock the loan row (`SELECT … FOR UPDATE`) first, on every path that moves money on a loan or writes its schedule.**
  - It uses the existing `LoanRepository.findByIdForUpdate` (`PESSIMISTIC_WRITE`) through a new private `lockedLoan(id)` in `LoanService`.
  - **`LoanService` paths:** `approveLoan`, `rejectLoan`, `disburseLoan`, `makeRepayment`, `repayFromSheet`, `writeOffLoan`, `undoWriteOff`, `waiveInterest`, `forecloseLoan`.
  - **Other services:**
    - `LoanAccrualService.runCloseOfBusiness` (nightly accrual, per loan);
    - `LoanImpairmentService.measure`;
    - `ChargeService` add / pay / waive / delete loan charge, through `entityManager.find(Loan.class, id, PESSIMISTIC_WRITE)` (it avoids importing `LoanRepository`).
  - **Effect:** a second teller **waits** a moment instead of getting an error.
  - **Lock order is always loan → account:** accounts are locked inside `AccountService.debitForSubledger` / `creditForSubledger`, called after the loan. No path locks an account and then a loan, so this cannot deadlock against transfers.
- b: optimistic only. Every collision becomes a `409` the teller must retry, and a collection sheet would fail whenever any of its loans is touched at the same moment.

### L3-2. A backstop on the schedule rows
- **a (recommended): `@Version` on `LoanRepaymentSchedule`.**
  - Migration V89 adds `version BIGINT NOT NULL DEFAULT 0`.
  - A writer that forgets the lock (a future job, bulk import) gets an optimistic-lock failure. That is a `409 CONCURRENT_UPDATE` on a request (existing handler); in a nightly job, that loan's step fails and is logged. Either way, never a silent overwrite.
- b: lock only. It relies on every future writer remembering the lock.

## Changes

- **`loan/LoanService.java`:** `lockedLoan(id)`, used by the nine paths above. Reads (`getLoan`, the quote, the schedule) keep `findById`.
- **`loan/LoanAccrualService.java`, `loan/LoanImpairmentService.java`:** per-loan entry points lock the loan.
- **`charge/ChargeService.java`:** add / pay / waive / delete lock the loan before changing the charge.
- **`loan/LoanRepaymentSchedule.java`** (`@Version private Long version`) + **NEW `V89__loan_schedule_version.sql`**.
- **Tests:** `LoanServiceTest` stubs `findByIdForUpdate` on the writing paths; `ChargeServiceTest` stubs `find(Loan.class, id, PESSIMISTIC_WRITE)`.
- **Docs:**
  - CLAUDE.md Loan module: "every path that changes a loan or its schedule takes the loan row lock first; order loan → account". The wrong "`Loan` has no `@Version`" notes are corrected in the new cba-log entry (cont. 156); old entries stay, the log is history.
  - API surface unchanged (`409 CONCURRENT_UPDATE` already documented).

## Verification

- **NEW `LoanConcurrencyIT`** (HTTP + Postgres). Each case is deterministic and fails on unchanged code.
  1. **A repayment waits for the loan lock:** the test holds `SELECT … FOR UPDATE` on the loan from its own connection and starts an interest-only repayment in another thread. Assert: not finished after 1 s; finishes after release.
  2. **Two interest-only repayments at once both count:** the schedule's interest paid = the sum of both; 1101 credits = Σ interest paid; the account debited exactly twice.
  3. **Nightly accrual and a charge payment wait for the lock too** (the same technique as case 1, for `runCloseOfBusiness` and `POST /loans/{id}/charges/{cId}/pay`).
  4. **The schedule version:** a stale schedule row (version bumped by SQL under a loaded entity) fails on flush with an optimistic-lock error. It is not overwritten.
- **Existing suites:** `GroupCollectionsIT` (sheet lines lock each loan), `LoanGlPostingIT`, `LoanAccrualIT`, `LoanImpairmentIT`, `ScheduleRoundingIT`, `WholePayoffAndChargesIT`, `CobJobsIT`.
- **Full backend run:** `./mvnw clean verify -Pfull-integration`, with coverage ≥ 70% and SpotBugs 0.

## Not in L.3

- The arrears batch (`ArrearsClassificationJob`) writes loans in chunks via `saveAll`. The loan's `@Version` already makes it fail rather than overwrite, and it runs at 23:55. Locking it would hold many rows for a chunk.
- Items 2 (Dependabot alerts) and 3 (configurable CBN fee caps) follow as their own PRs.
