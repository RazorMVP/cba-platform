# L.2 — Payoff quotes and loan charges in whole minor units; percentage charges calculated

> Status: approved 2026-12-23 (user: "go L.2"; every recommendation accepted, L2-1a–L2-3a).
> After approval: copy to `docs/plans/2026-12-23-l2-payoff-and-charges-whole-minor-units.md`, add a README row, commit with the PR. Branch `l2-payoff-charges`, worktree `CoreBanking-worktrees/l2`, off main `67bfab7`.

## Context

L.1 (#413) made every **instalment** a whole kobo/cent. Two amounts a borrower pays are still not whole, and a third is wrong:

1. **The foreclosure (early payoff) quote** (`LoanService.quote`, used by `GET /loans/{id}/foreclosure-quote` and `forecloseLoan`):
   - It adds the interest earned so far in the current period, from `LoanAccrualService.accruedBy`, which is 4 dp, rounded down.
   - On loans re-rounded by L.1 it also adds the last instalment's sub-unit principal.
   - So the payoff is, for example, ₦1,012,345.6789, and the account debit or teller cash moves a fraction of a kobo.
2. **Loan charge amounts** are accepted with any number of decimals:
   - the amount typed on `POST /loans/{id}/charges`;
   - a FLAT charge definition's amount;
   - a client charge;
   - a loan product's `originationFee`, which is deducted from the proceeds at disbursement.
   - The pay command then collects `amountOutstanding` exactly.
3. **Percentage charges are never calculated (a defect, found while scoping).**
   - `ChargeService.addLoanCharge` uses the typed amount; with no typed amount it uses the definition's amount for FLAT only, else `400 CHARGE_AMOUNT_REQUIRED`.
   - The web's Add Charge form (`loan-detail.ts` `onAddChargeDefChange`) prefills the amount with the definition's `amount`, which for a percentage definition **is the percentage**, and sends it as money.
   - So a "2.5% of the loan amount" management fee is booked as **₦2.50**: income recognised and collected at a fraction of what the contract says.
   - The L.1 note "percent-based charges can carry fractions" understated this.

**Intended outcome:** every amount a borrower is asked to pay is a whole minor unit of the loan's currency. A percentage charge is the percentage of its base, calculated by the backend.

## Basis (cited before the recommendations)

- **IFRS 9 §3.2.3(a) and §3.2.12:** a loan is derecognised when the contractual rights to its cash flows expire (it is paid off). The difference between its carrying amount at that date and the consideration received goes to profit or loss. A payoff rounded to a whole kobo differs from the 4-dp receivable by less than one unit, and that difference is P&L on derecognition.
- **CBN prudential guidelines §15.8:** interest on a non-performing loan stays in suspense until received in cash. Any uncollected sub-unit remainder of suspended interest is reversed out of suspense (DR 2200), never released to income.
- **IFRS 15 §47 and IFRS 9 B5.4.2:** a fee is measured at the consideration the contract states. For a percentage fee, that is the percentage of its base. An origination fee stays part of the effective interest rate, as today.
- **Fineract / Mifos** `chargeCalculationType` follows the same semantics: % of loan amount, % of interest, % of amount + interest, the amount derived and rounded to the currency's digits.
- **CBN Guide to Charges by Banks, OFIs and NBFIs (2020)** states several loan fees as a percentage of the loan amount (I will confirm the exact items in the guide's text before quoting it in the docs). Enforcing its caps is not in L.2.
- **Rounding mode:** HALF_EVEN, as in L.1 (L1a).

## Decisions (my recommendation first)

### L2-1. Foreclosure quote
- **a (recommended): round the quote's total HALF_EVEN to the minor unit; interest absorbs the difference.**
  - Principal, fees and charges stay as they are; principal still equals `outstanding_balance` and GL 1100.
  - If interest would go below zero, round the total up instead (the same edge rule as L.1).
  - On settlement, collected interest is compared with the interest receivable (accrued − paid − waived):
    - **Collected more:** `closeOut` already books interest received ahead of accrual as income.
    - **Collected less:** the excess accrual is taken back first, through L.1's `LoanGlPosting.postAccrualCorrection` (RNDA): DR income, or DR 2200 for a non-performing loan, / CR 1101. For a non-performing loan `interest_in_suspense` is reduced too.
    - The correction runs **before `closeOut`**, which otherwise releases all remaining suspense to income.
  - The rounding difference is put on the current-period instalment, so the schedule's interest paid equals what was collected.
- b: round only the earned interest down. This leaves L.1's last-instalment principal fractions in the total, so the payoff is still not whole.

### L2-2. Amounts entered by staff
- **a (recommended): refuse more decimals than the currency has, with `400 INVALID_AMOUNT`** (L.1's code and helper `RepaymentScheduleEngine.isWhole`). It applies to:
  - the typed amount on add loan charge (the loan's currency);
  - a FLAT charge definition's amount on create/update (the definition's currency); a percentage definition's amount is a percentage and keeps its 4 dp;
  - a client charge amount;
  - a loan product's `originationFee` on create/update (the product's currency).
  - Why: a refusal shows the typo; rounding silently hides it.
- b: round silently.

### L2-3. Percentage charges
- **a (recommended): the backend calculates them.** When the definition is a percentage:
  - amount = percentage × base, rounded HALF_EVEN to the minor unit;
  - **base** depends on the type:
    - `PERCENT_OF_AMOUNT`: the loan amount (`approvedAmount`, else `principalAmount`);
    - `PERCENT_OF_INTEREST`: the contract's scheduled interest (Σ `interest_due`), projected with `RepaymentScheduleEngine.generateAnnuitySchedule` before disbursement (it saves nothing);
    - `PERCENT_OF_AMOUNT_AND_INTEREST`: both;
  - a typed amount on a percentage charge → `400 CHARGE_AMOUNT_CALCULATED` ("…is 2.5% of the loan amount; it is calculated, not typed");
  - a DISBURSEMENT percentage charge is calculated the same way and deducted from the proceeds, as today;
  - `LoanCharge` keeps the percentage and the base used in the audit entry (`percentage`, `base`).
  - **Web:** Add Charge on loan detail stops prefilling the percentage. For a percentage definition it hides the amount field and says "2.5% of the loan amount — calculated when added". It sends no amount, and a refusal shows the backend's message (it said "Failed to add charge.").
- b: keep typed amounts and only fix the web prefill. Staff would still calculate by hand.

## Changes (with every "a")

- **`loan/LoanService.java`:**
  - `quote()`: round the total and put the difference in interest.
  - `forecloseLoan()`: apply the difference to the current-period instalment; run `postAccrualCorrection` before `closeOut`, reducing suspense when non-performing.
  - Shared rounding helpers come from `RepaymentScheduleEngine` (`minorDigits`, `toMinorUnit`, `isWhole`).
- **`charge/ChargeService.java`:**
  - percentage calculation in `addLoanCharge`, through a NEW package-private `calculatedAmount(def, loan)`;
  - `INVALID_AMOUNT` / `CHARGE_AMOUNT_CALCULATED`;
  - definition and client-charge validation.
- **`product/ProductService.java`:** origination fee validation.
- **Web:** `loan-detail.ts/.html` (Add Charge), `loan.service.ts` (`addCharge` amount optional), and their specs.
- **Docs:**
  - api-reference + matrix + Postman (add charge: amount optional/refused for percentage charges, new errors; foreclosure quote whole);
  - `check-doc-copies --write`;
  - CLAUDE.md: Loan module "not yet whole" sentence replaced; Charges module (percentages calculated); version rows;
  - cba-log cont. 155.
- **No migration.**

## Verification

- **NEW `WholePayoffAndChargesIT`** (HTTP + Postgres). Every case is checked to fail on unchanged code first.
  - A mid-period foreclosure quote is whole. Foreclosing posts it; the loan is FORECLOSED; its 1101 is 0; the trial balance is balanced.
  - A loan given L.1's re-rounded schedule (fractional last principal, made by SQL) has a whole quote.
  - Collected below receivable: an RNDA correction posts. A non-performing loan takes it from 2200, its suspense ends at 0, and income equals cash received.
  - Percentages: 2.5% of ₦1,000,000 = ₦25,000.00. % of interest uses the projected schedule before disbursement and the real schedule after. % of amount + interest. A DISBURSEMENT percentage charge is deducted from the proceeds.
  - Refusals: typed amount on a percentage charge → 400; typed ₦10.005 → 400; FLAT definition 10.005 → 400; origination fee 0.005 → 400.
- **Unit tests:** `ChargeServiceTest` (calculation per type, HALF_EVEN, JPY 0 digits), `LoanServiceTest` (quote rounding, the edge rule).
- **Existing suites:** `LoanForeclosureIT`, `LoanChargesIT`, `LoanAccrualIT`, `ScheduleRoundingIT`, `LoanImpairmentIT`, `LoanOpeningBalanceIT`.
- **Full backend run:** `./mvnw clean verify -Pfull-integration`, with coverage ≥ 70% and SpotBugs 0.
- **Web:** `ng test`, lint, build. A visual test checks the Add Charge request body `exact` for a percentage charge (no amount) and a FLAT one. Nothing on screen changes outside the Add Charge dialog.

## Not in L.2

- Enforcing CBN fee caps.
- Installment and overdue charges added automatically by a job (none exist).
- `Loan` still has no `@Version` (raised in G1b).
- No repair of stored charges: no deployed backend holds real loans, and the demo data seeds no fractional charge.
