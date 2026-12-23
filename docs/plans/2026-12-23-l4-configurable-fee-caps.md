# L.4 — CBN loan-fee caps as configurable, dated rules

> Status: approved 2026-12-23 (every recommendation accepted, L4-1a–L4-7a); L.4a merged #418 `78afe11`; L.4b (screen) merged #419 `b137dda`. User: "3. CBN fee caps (from L.2), this should be made a configurable item, because the charges are updated regularly."
> After approval: copy to `docs/plans/2026-12-23-l4-configurable-fee-caps.md`, add a README row, commit with the PR. Branch `l4-fee-caps`, worktree `CoreBanking-worktrees/l4`, off main `80ff8d0`.

## Context

- Since L.2 the backend **calculates** percentage charges, but nothing **limits** them. A loan can carry a 10 % management fee, and a penalty can be charged the day after a due date.
- CBN caps loan fees, and it revises them:
  - The 2020 guide is in force.
  - A revised guide (circular 21 April 2026) was issued as an exposure draft, with comments due 8 May 2026. Neither CBN nor any source I found confirms it was finalised.
- **Wanted:** caps are **data the bank updates**, effective-dated, each with its source. A charge above the cap in force is refused, never silently booked.

## The source text (read from the CBN PDFs, 2026-12-23)

**Guide to Charges by Banks, Other Financial and Non-Bank Financial Institutions, effective 1 January 2020**

| Item | Text |
|---|---|
| Preface | "may be reviewed from time to time to reflect changes in the business environment" |
| §2.1.9 Penal rate | Naira: "Maximum of 1% flat per month of unpaid amount in addition to charging current rate of interest on outstanding debt". Foreign currency: "Maximum of 0.25% flat per month of unpaid amount". Footnote 4: "Seven (7) days grace period shall be allowed before penal charge shall be applied" (Part 2A, MFBs: three days) |
| §2.2 Lending fees | "Total lending fees shall not exceed 2 per cent" |
| §2.2.1 Management fee | "Negotiable subject to maximum of 1% of the principal amount disbursed (one off charge)". "Covering processing, appraisal, ancillary and other related fees on a new loan application". Not applicable to a restructured facility |
| §2.2.2 Facility enhancement fee | "maximum of 1% of the additional amount disbursed". Where it applies, the management fee doesn't |
| §2.2.3 Restructuring fee | "maximum of 0.5% of the outstanding amount being restructured" |
| §2.2.4 Commitment fee | "maximum of 1% on the undisbursed amount (one-off charge)" |
| Part 2A, MFBs §2.5–2.9 | the same caps |

**2026 revised guide (CBN PDF "Signed Guide to Charges April 2026"; draft status per the press):**
- §2.1: "All interest/lending rates, inclusive of all applicable fees, shall be quoted … strictly on an Annual Percentage Rate (APR) basis."
- Guidance Notes 1.4: "Except for penal charge, no other fee or rate associated with a credit … not included in the APR shall be chargeable".
- It has **no separate management, commitment or restructuring fee caps**.
- §2.1.17 keeps the penal caps: 1 % per month (naira), 0.25 % per month (foreign currency).
- Notes 1.7: 7 days' grace (banks, PMBs, DFIs) or 3 days (MFBs).

So the next revision **removes** most of the 2020 caps. A data model that can only add caps would not survive that revision.

## Decisions (my recommendation first)

### L4-1. Where caps live
- **a (recommended): a `charge_caps` table of dated rules**, managed by ADMIN through an API. Each rule holds:
  - category, currency scope (LOCAL = the bank's functional currency, FOREIGN, ANY), maximum %, grace days (penal only);
  - `effectiveFrom` and an optional `effectiveTo`;
  - `source` (e.g. "CBN Guide to Charges 2020 §2.2.1").
  - The charge's own date picks the rule, so a revision is a new rule with a start date: the history stays, and a loan is judged by the rule in force when the fee was charged. Same pattern as rate charts (R).
- b: global-configuration keys. They carry one value with no history and no source, and can't express "removed from 1 May".

### L4-2. What a charge is, for the caps
- **a (recommended): a charge definition gets an optional `regulatoryCategory`**: MANAGEMENT_FEE, FACILITY_ENHANCEMENT_FEE, RESTRUCTURING_FEE, COMMITMENT_FEE or PENAL_CHARGE. Two defaults so nothing already set up goes unchecked:
  - a `penalty` charge is PENAL_CHARGE;
  - an untagged DISBURSEMENT charge is MANAGEMENT_FEE (the product's `originationFee` too — it is the same fee).
- Other untagged loan charges are checked only against the total.

### L4-3. What a breach does
- **a (recommended): refuse with `400 CHARGE_EXCEEDS_CAP`**, naming the rule, its source, the base, the maximum and what is already charged. 2026 preface: "the charge applied shall not exceed the maximum". Where it's checked:
  - adding a charge to a loan;
  - disbursement (the product fee and the disbursement charges together; the product fee can change after charges were added);
  - saving a percentage definition whose percentage is above the cap in force today.
- b: warn only. That books the over-cap fee anyway.

### L4-4. What is seeded
- **a (recommended): the 2020 guide's caps, effective 2020-01-01, open-ended**, each with its § as source. The 2026 draft is **not** seeded, because its status is unconfirmed. If it is finalised, an admin ends the four fee rules and the 2 % total, and keeps the penal rules (or adds new ones). That exact change is one of the verification cases.
- Grace days seeded at **7** (banks). An MFB deployment changes it to 3.

### L4-5. How each cap is measured (with the loan features that exist today)

| Category | Base | Charges counted |
|---|---|---|
| MANAGEMENT_FEE | principal (approved, else applied for) | product origination fee + every MANAGEMENT_FEE charge not waived |
| COMMITMENT_FEE | undisbursed amount: the approved amount before disbursement, 0 after | COMMITMENT_FEE charges |
| RESTRUCTURING_FEE | outstanding principal on the charge's date | every RESTRUCTURING_FEE charge on the loan (as built, after the commit security review: "of the same date" could be repeated under different due dates) |
| FACILITY_ENHANCEMENT_FEE | additional amount disbursed. **The system has no top-ups, so the base is 0 and such a charge is refused** | — |
| TOTAL_LENDING_FEES (rule only) | principal | product origination fee + every non-penalty loan charge not waived |
| PENAL_CHARGE | Σ over overdue instalments: unpaid amount × whole months past due, counting from the end of the grace period | penalties added since the oldest of those instalments fell due (by the day added, never the due date); a penalty is checked today; **none allowed within the grace period** |

- Currency scope LOCAL vs FOREIGN is decided by the loan's currency against `FunctionalCurrency`.
- Caps are compared after HALF_EVEN rounding to the minor unit (L.1/L.2), so a fee exactly at the cap passes.

### L4-6. Changing a rule
- **a (recommended):** a rule that is in force, or already past, keeps its numbers (`409 CHARGE_CAP_IN_FORCE`). It can only be ended, today at the earliest; you then add the next rule. A rule not yet in force can be edited or deleted.
- Two rules of the same category and scope never overlap in time (`400 OVERLAPPING_CAPS`).
- Every change is audited with before/after values.
- Why: what a loan was checked against must stay readable; same reasoning as rate charts in use.

### L4-7. Split
- **a (recommended): L.4a backend (this plan), L.4b screen.** L.4b: a System → Charge Caps grid with an add/end dialog, plus "Regulated as" on the Charges form. Same split as N / N-2 and P / P-2.

## Changes (L.4a)

- **NEW `charge/ChargeCap.java`, `ChargeCapRepository`, `ChargeCapService`, `ChargeCapController`** — `GET /api/v1/charge-caps?date=` (ADMIN, TELLER), `POST` / `PUT /{id}` / `DELETE /{id}` (ADMIN). The overlap and date checks reuse the shape of `product/RateChartService.requireNoOverlappingChart` and its `INVALID_DATES` check.
- **NEW `charge/ChargeCapGuard`:**
  - `requireWithinCaps(loan, newCharge, date)` — called by `ChargeService.addLoanCharge` after the amount is known (after `calculate`);
  - `requireOriginationWithinCaps(loan, date)` — called by `LoanService.disburseLoan` before any posting (next to the `productFee` read at `loan/LoanService.java:156`);
  - `requireDefinitionWithinCap(def)` — called by `createCharge` / `updateCharge`.
  - Reuses `LoanRepaymentSchedule.unpaid()` and the "derived overdue" rule (dueDate < date, not settled) for penal; `FunctionalCurrency` for scope.
- **`ChargeDefinition`:** `regulatoryCategory` (+ request/response field; LOAN charges only, else `400 CATEGORY_ONLY_FOR_LOAN_CHARGES`).
- **NEW `V90__charge_caps.sql`:** the table, `charge_definitions.regulatory_category`, the seven 2020 rules.
- **Tests:** NEW `ChargeCapIT` (HTTP + Postgres) and unit tests for the guard's maths.
- **Docs:** api-reference (new section + matrix rows), Postman folder "Charge caps" with examples, CLAUDE.md (Charges module + a new "Fee caps" note), cba-log cont. 158, plan in `docs/plans/`.

## Verification

- **`ChargeCapIT`:**
  1. A 1 % management fee passes; 1.01 % → `400 CHARGE_EXCEEDS_CAP`. A product origination fee plus a disbursement charge above 1 % together are refused at disbursement.
  2. Total: three fees each within its own cap but above 2 % in total → refused.
  3. Penal: refused on day 5 after the due date; allowed after the 7 grace days up to 1 % of the unpaid amount for the first month; one kobo more is refused. A USD loan uses 0.25 %.
  4. **A revision:** end the 2020 management rule today and add a 0.5 % rule from tomorrow. A fee today is checked at 1 %, a fee dated tomorrow at 0.5 %. Editing the in-force rule's percentage → `409 CHARGE_CAP_IN_FORCE`; an overlapping rule → `400 OVERLAPPING_CAPS`.
  5. **The 2026 shape:** end the fee rules and the total, keep penal; a 3 % fee then passes, and penal is still capped.
  6. A percentage definition of 1.5 % tagged MANAGEMENT_FEE → refused at save.
- Existing ITs that add fees (`WholePayoffAndChargesIT`, `LoanGlPostingIT`, `GroupCollectionsIT`, `LoanAccrualIT`): adjust any fixture fee above a cap, and say so in the log.
- Full `./mvnw clean verify -Pfull-integration`, coverage ≥ 70 %, SpotBugs 0, OpenAPI snapshot regenerated (new paths and the new field).

## Not in L.4a

- **APR disclosure** (the 2026 draft's core rule). It is a calculation and disclosure feature of its own; propose it once the guide is final.
- Caps on deposit-account and card charges (other sections of the guide).
- `LoanProduct.latePaymentFee` is still read by nothing; out of scope.
- No repair of charges already booked: no deployed backend holds real loans.

## L.4b as built (cont. 159)

- **System › Charge Caps** (`features/system/charge-caps`, lazy route): the rules in force today, or all of them, each in words — "1% a month of the unpaid amount, after 7 days' grace", "Bank currency (NGN)", its dates and its source.
- **No buttons inside grid cells.** The grid gives each row one tab stop, and Enter or a click opens it (shared `app-data-grid` rule). So a row opens to **End** when the rule is in force, or to **Edit** — with **Delete** in the dialog — when it hasn't started; the last column shows the word as a cue. End sends the whole rule back with only `effectiveTo` changed, because the backend refuses any other change to a started rule.
- **Long text wraps.** Sources and limits are read whole, so `app-data-grid` gained `wrap` columns (`wrapText` + `autoHeight`, which needs `RowAutoHeightModule`).
- **Charges form: "Regulated as"**, for loan charges only. A penalty can only be a penal charge, and a fee never one. The field is sent only when it holds a tag, or as `null` to clear one, so an untagged charge sends exactly the body it sent before (pinned in commit A). The backend stores whatever it is sent, so before L.4b an edit from the screen would have dropped a tag.

