# L.1 — Loan instalments in whole minor units (kobo, cents)

> Status: approved 2026-12-23 (every recommendation accepted, L1a–L6a). User: "option 1, a separate PR that rounds new loan schedules to whole kobo and fixes the schedules of loans already running, before G1b-2".
> After approval: copy to `docs/plans/2026-12-23-l1-schedule-whole-minor-units.md`, add a README row, commit with the PR. Branch `l1-schedule-rounding` (worktree `CoreBanking-worktrees/l1`, off main `84743ae`; independent of #412).

## Context

`RepaymentScheduleEngine` (`backend/.../loan/RepaymentScheduleEngine.java`) builds every instalment at `SCALE = 4` (for example ₦106.6243). Cash and account debits move whole kobo, so:

- **Paying ₦106.62** leaves ₦0.0043 unpaid. The instalment stays PARTIALLY_PAID (`LoanRepaymentSchedule.refreshStatus` settles it only when `unpaid()` is 0), so a borrower who paid in full counts days past due. That feeds arrears, the 90-day suspense rule and the IFRS 9 stage.
- **Paying ₦106.63** works until the last instalment, where it is more than the loan owes (`REPAYMENT_EXCEEDS_OUTSTANDING`). A loan can't be closed with whole-kobo payments.
- **Running loans carry fractions in three places:**
  - their remaining instalments;
  - `outstanding_balance`, because past allocations of whole-kobo payments against 4-dp interest left fractional principal;
  - instalments touched by an interest waiver: scope ALL sets `interest_due` to what has accrued, which is 4 dp (`LoanService.waiveInterest`).

**Intended outcome — one invariant:** every amount a borrower is asked to pay on a loan (each instalment's unpaid total, and the loan's total) is a whole minor unit of the loan's currency.

**Accrual is unaffected.** It stays at 4 dp: it is the bank's internal estimate (`LoanAccrualService.accruedBy` rounds down), not an amount anyone pays.

## Basis (cited before the recommendations)

- **IFRS 9, Appendix A ("effective interest rate"):** the rate discounts the loan's *contractual* cash flows. Those can only be whole minor units, so a 4-dp schedule computes the rate on cash flows the borrower can't pay.
- **IFRS 9 B5.4.6:** when estimated contractual cash flows are revised, the gross carrying amount is adjusted and the difference goes to profit or loss. Re-rounding a running loan's remaining interest by less than one kobo is such a revision.
- **IFRS 9 §5.4.3 / IAS 8 §8:** the change is immaterial, so the stored effective rate is kept rather than recomputed, and it is not booked as a modification loss.
- **CBN:** I found no CBN rule on the rounding *mode*, so the choice below follows Apache Fineract.
- **Fineract:** rounds each instalment to the currency's `digitsAfterDecimal` and the product's `installmentAmountInMultiplesOf`, puts the residue on the last instalment, and uses the global "rounding mode" (default HALF_EVEN).

## Decisions (my recommendation first)

### L1. Rounding mode
- **a (recommended): HALF_EVEN** (banker's rounding) for the EMI and each period's interest. It is unbiased across thousands of loans (it doesn't systematically favour the bank or the borrower), and it is Fineract's default.
- b: HALF_UP — familiar from loan statements, but biased slightly upwards (every amount that ends in exactly half a kobo rounds up).

### L2. `installmentAmountInMultiplesOf` (a product field nothing reads today)
- **a (recommended): honour it for new loans.** The EMI is rounded to that multiple (for example ₦100), never below one minor unit; the last instalment takes the residue. The field is on the product screen today and silently does nothing — the same kind of defect we've been fixing.
- b: leave it for later.

### L3. Running loans — how the remaining instalments are made whole
- **a (recommended): interest absorbs the sub-kobo difference; principal is never touched.**
  1. Take the loan's unsettled instalments in due-date order.
  2. Round the *cumulative* unpaid total (HALF_EVEN). Each instalment's new unpaid total is the difference between consecutive rounded cumulatives.
  3. Apply each instalment's difference Δ to its `interest_due`.

  Each Δ is under one kobo; the loan's net change is at most half a kobo. Principal stays exactly equal to `outstanding_balance` and to the GL portfolio (1100). If an instalment has no unpaid interest to lower, that step rounds up instead.

  Why: interest is the contractual estimate being revised (B5.4.6). Changing principal would need a principal write-down journal and would break the 1100 reconciliation.
- b: round each instalment on its own. Simpler, but a 12-instalment loan can move by up to 6 kobo net instead of half a kobo.

### L4. GL effect on running loans
- **a (recommended): post only what accrual can't post itself.**
  - **Δ lowers interest below what was already accrued** (a past or current period): reverse the excess.
    - Performing loan: DR interest income / CR 1101.
    - Non-performing loan: DR 2200 / CR 1101 (its accrued interest is in suspense, CBN §15.8).
    - NEW `LoanGlPosting.postAccrualCorrection` (kind `RNDA`). A foreign-currency loan's income goes through `AccountGlPosting.addProfitOrLoss`, like every loan P&L line.
  - **Δ raises interest:** the next accrual run posts it — `LoanAccrualService.accrueThrough` already posts the positive delta to its target.
  - **Written-off loans:** schedule only, no journal. Their balances are off the books; recoveries post to the write-off account.
- b: also recompute the effective rate and fee amortisation. Immaterial (IAS 8 §8) and much more risk.

### L5. How the running-loan fix is run
- **a (recommended): an ADMIN command with a dry run.**
  - NEW `POST /api/v1/loans/schedule-rounding?dryRun=true|false`.
  - It reports loans checked, loans changed, interest change per currency and corrections posted.
  - One audit entry per changed loan: `LOAN SCHEDULE_ROUNDED` (Δ total, instalments changed).
  - One transaction per loan, under a session advisory lock; two runs at once → `409 ROUNDING_RUNNING`.
  - Idempotent: an already-whole loan has Δ = 0.
  - Runbook §9: after deploy, dry run → review → run, in a quiet window (not during CoB).

  Why: a correction to customers' loan balances goes through change control. Someone runs it deliberately and sees what it did; it isn't a side effect of a pod starting.
- b: automatic at startup, like `CustomerNameIndexRebuilder`. No step to forget, but money moves on boot with no review.

### L6. Keeping the invariant after the fix
- **a (recommended): the same routine runs after every interest waiver, and repayments refuse sub-minor-unit amounts.**
  - `ScheduleRounding.reround(loan)` (shared with L5) runs after a waiver, in the same transaction, posting its correction (L4).
  - `makeRepayment` refuses an amount with more decimal places than the currency: `400 INVALID_AMOUNT`, as G1b already does for sheet lines.
  - Without both, a waiver or a 4-dp payment brings fractions back the day after the fix.
- b: schedule and running loans only. The fractions come back.

## Changes (with every "a")

- **`RepaymentScheduleEngine.generateAnnuitySchedule`:**
  - Takes the currency's digits and the product's multiple from the loan's product.
  - EMI rounded HALF_EVEN to the multiple (minimum one minor unit); each period's interest rounded HALF_EVEN to the minor unit; principal = EMI − interest.
  - The last instalment takes the remaining principal plus its interest.
  - Zero-interest loans: principal / n rounded, remainder on the last instalment.
  - The `SCALE` constant goes; digits come from `java.util.Currency.getInstance(code).getDefaultFractionDigits()` (NGN 2, JPY 0, KWD 3), via `CurrencyCodes.parse` (`common/money`).
- **Application (`LoanService.validateLoanParameters`):** a principal with more decimal places than the currency → `400 INVALID_AMOUNT`.
- **NEW `loan/ScheduleRounding.java`:**
  - `reround(Loan) → Result(delta, changedInstalments, corrections)` implements L3 and L4.
  - `run(boolean dryRun) → Report`.
  - It uses `LoanRepaymentSchedule.unpaid()` / `unpaidInterest()` / `refreshStatus` and never recomputes "owed" itself (CLAUDE.md rule). An instalment whose new unpaid total is 0 becomes PAID.
- **NEW `LoanGlPosting.postAccrualCorrection(loan, amount, toSuspense, date)`:** DR income (or 2200) / CR 1101.
- **`LoanService.waiveInterest`** calls `reround` at the end; **`makeRepayment` / `repay`** get the minor-unit check.
- **`LoanController`:** the new endpoint (ADMIN), audited.
- **Docs:** CLAUDE.md Loan module ("instalments are whole minor units") and backend version row; api-reference + matrix + Postman (`check-doc-copies --write`); runbook §9 (the post-deploy run); cba-log cont. 153.
- **No migration:** the columns stay `NUMERIC(19,4)`, because accrual needs the precision.

## Verification

- **`RepaymentScheduleEngineTest`** — these fail on today's engine (commit A pins the 4-dp behaviour):
  - every principal, interest and total has no more than the currency's digits;
  - Σ principal = the amount lent, and the last instalment absorbs the residue;
  - NGN, JPY (0 digits) and a ₦100 multiple;
  - HALF_EVEN cases.
- **NEW `ScheduleRoundingIT`** (HTTP + Postgres), on a loan given a 4-dp schedule by SQL (as today's engine writes it) with one whole-kobo payment made:
  - the dry run reports and changes nothing;
  - the run makes every unpaid total whole, and principal still equals `outstanding_balance`;
  - an over-accrued past instalment gets the RNDA correction, and 1101 = Σ(accrued − paid − waived);
  - the trial balance is balanced;
  - a second run changes nothing;
  - a non-performing loan's correction hits 2200; a written-off loan is changed with no journal;
  - after the run, paying each instalment's whole amount closes the loan;
  - a waiver (scope ALL) leaves whole amounts;
  - a 4-dp repayment → 400;
  - two runs at once → one `409 ROUNDING_RUNNING`.
- **Existing suites:** `LoanAccrualIT`, `LoanWaiverIT`, `LoanImpairmentIT`, `LoanOpeningBalanceIT`, `GroupsIT` (its due-by-meeting figures come from the schedule).
- **Full build:** `./mvnw clean verify -Pfull-integration` (coverage ≥ 70%, SpotBugs 0); OpenAPI snapshot regenerated and reviewed.
- **Web:** nothing changes. Amounts are already shown through the `money` pipe; the visual fixtures hold their own figures.

## Not in L.1 (found while scoping)

- **Foreclosure quote:** the current period's interest is accrued pro rata at 4 dp, so the payoff amount can carry a fraction. It needs its own rounding rule, because closeOut only handles interest received *ahead* of accrual.
- **Percent-based loan charges** (`PERCENT_OF_AMOUNT`) can carry fractions, and the pay command collects `amountOutstanding` exactly.
- **`Loan` has no `@Version`** (the column exists), so two repayments of one loan at the same moment can overwrite each other. Raised in G1b.
- **Interaction with #412 (G1b):** `GroupCollectionsIT.due()` rounds up (CEILING), which is a no-op once schedules are whole. The PRs merge in either order; only the cba-log and CLAUDE.md rows conflict.
