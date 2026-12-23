> Status: approved 2026-12-22 (user: "Do 1, then 2, then 3", then "go G.1"; every recommendation accepted). G1a: #409, merged `84743ae`. G1b (user: "go G1b"): #412, merged `05c1b23`. L.1 (#413, merged `bce1873`) first. G1b-2 (user: "go G1b-2"): built — the till is chosen as teller desk → its open session (no endpoint lists "my open tills"; the backend refuses another cashier's till).

# G.1 — Group collections and GLIM


## Context

Restyle 3a-4a/4b put the groups screens on the real API. Two things are left, both money or a bank decision:

- **A collection sheet can be generated and read, but nothing records what was collected.** `CollectionSheet` has `PENDING`/`PROCESSED` and items with `collectedAmount`/`collected`, never written.
- **GLIM is read-only and can never have a row.**
  - `glim_accounts` (V7) points at a "parent group loan" and needs `principal_share` / `outstanding_share` (NOT NULL).
  - The entity maps V29's `individual_amount` / `currency_code` instead.
  - No endpoint creates a row.

What the code does today (read 2026-12-22):

- **A loan has no link to a group.** `Loan` has customer, product and linked account only. `LoanApplicationRequest` has no `groupId`.
- **A sheet sweeps every ACTIVE / IN_ARREARS loan of every active member** (`GroupService.generateCollectionSheet`). A member's personal loan, unrelated to the group, lands on the group's sheet.
- **Repayment path to reuse:** `LoanService.makeRepayment` (`backend/.../loan/LoanService.java`):
  - `LoanPaymentSource` ACCOUNT (the borrower's own account) or CASH + till session;
  - `accrueThrough`, then `allocate` (fees → interest → principal, oldest first), then `LoanGlPosting.postRepayment`;
  - refuses more than owed (`REPAYMENT_EXCEEDS_OUTSTANDING`);
  - cash goes through `TellerService.recordLoanCash`, which runs `TillOperator.requireCashier` (T.2).
- **A loan repayment cannot be reversed.** No endpoint exists, so a wrong collection can't be undone.

## Basis (cited before the recommendations)

- **CBN 2020 MFB guidelines:**
  - Group solidarity lending is the preferred model: **each borrower takes an individual loan, and the group carries shared responsibility**.
  - Micro loans may carry joint and several guarantees, and mandatory group savings.
  - Source: CBN, *Guidelines for the Regulation and Supervision of Microfinance Banks* (Jan 2020), credit risk section.
- **CBN CRMS circular (April 2021):**
  - MFBs must report **every** credit facility to the CRMS monthly, each individual borrower tagged by **BVN**.
  - BVN and TIN are the only basis for regulatory returns.
  - A loan held only at group level can't be reported per member.
- **IFRS 9 unit of account:**
  - Each member's contract is a financial asset (§4.1, §5.5.1).
  - It is staged and measured for ECL on its own. Grouping by shared credit risk characteristics is allowed for measurement (B5.5.1–B5.5.6), but it never merges contracts.
- **IFRS 9 and the group guarantee:**
  - It may reduce ECL only if it is integral to the loan's contractual terms and not recognised separately (B5.5.55; IFRIC agenda decision March 2019).
  - CGAP's consensus guide warns these guarantees recover less than assumed.
  - So the group guarantee gets **no LGD credit**. The product LGD (2c) stays as it is.
- **Fineract:**
  - JLG loans are individual loans tagged with a group; collection sheets list them, and a sheet is saved by one command that applies bulk repayments.
  - GLIM (FINERACT-603, 1.4.0) is a parent loan whose repayment is spread over child loans.

## Decisions (my recommendation first)

### G1. The GLIM liability model
- **a (recommended): one loan per member, linked to the group. "GLIM" is the group's view of those loans.**
  - New `loans.group_id`, set at application (`groupId`). The borrower must be an active member of an ACTIVE group.
  - Each member's loan keeps its own schedule, accrual, ECL stage, write-off and CRMS line, as every loan does today.
  - `GET /groups/{id}/glimaccounts` lists the group's loans (same response shape).
  - The dead `glim_accounts` table goes: V87 drops it **only when empty**, else the backend refuses to start, as V82 did.
  - This is CBN's preferred solidarity model, and it needs no new accounting.
- b: Fineract-style parent loan with child loans. The parent isn't an asset of its own. Every posting has to be kept out of either the parent or the children (double-counting risk), and CRMS sees only the children anyway.
- c: one group loan with member shares. One contract, so one ECL stage for all members, and CRMS can't name the borrowers. This conflicts with CBN 2020 and the 2021 BVN rule.

### G2. What a sheet lists
- **a (recommended): only loans made through the group (`group_id` = the group).** A member's personal loan is collected at the branch, not at the group meeting. This is Fineract's JLG behaviour.
- b: every active loan of every member (today). This mixes personal debt into a group meeting where other members see it.

### G3. How a sheet is saved
- **a (recommended): all-or-nothing, in one transaction.**
  1. Every line is checked first, and every refusal comes back at once (`400 SHEET_LINES_INVALID`, one error per line).
  2. Each line then runs the existing repayment logic.
  3. The sheet becomes PROCESSED with `processed_at` / `processed_by`.

  Why: the meeting's cash is one bundle counted into one till. A half-saved sheet leaves the till and the loans out of step, and repayments can't be reversed to fix it.
- b: line by line, failures left PENDING. The till count and the ledger then disagree until someone notices.

### G4. Where the money comes from
- **a (recommended): each line is CASH or ACCOUNT.**
  - **CASH** goes into one till session named on the save. It must be the saver's own till (T.2 `requireCashier`) and in the loan's currency. The loan officer collects; the cashier counts and saves.
  - **ACCOUNT** debits the borrower's own account under the withdrawal rules, as `makeRepayment` does.
- b: cash only. Members who keep savings with the bank would have to withdraw cash just to repay.

### G5. Amounts
- **a (recommended): any amount from 0 to what the loan still owes.**
  - 0 = not paid (recorded on the line, the instalment stays overdue).
  - Below the due amount = a partial payment.
  - Above it = a prepayment, applied like any repayment.
  - Above outstanding is refused (`REPAYMENT_EXCEEDS_OUTSTANDING` on that line).
  - The check uses the loan **as it is at save time**, not the due amount stored when the sheet was generated.
- b: due amount or zero only. A member who pays half then can't be recorded at all.

### G6. Payment date
- **a (recommended): a sheet is saved on its meeting date. The payment date is that day.**
  - A later save → `409 SHEET_DATE_PASSED`. Those payments go in loan by loan through the repayment screen, which takes a payment date.
  - This keeps the GL date, the till date and the customer's payment date the same day.
  - A PENDING sheet can be deleted and generated again (`DELETE /collectionsheets/{id}`, PENDING only).
- b: save any day, dated the meeting. The journal would then be dated before the till session that holds the cash.

### G7. Joint liability in practice
- **a (recommended): the group covers a defaulter in cash at the meeting, on the defaulter's line.** Cash has no owner check. No automatic debit of other members' accounts. No LGD credit for the guarantee (see Basis).
- b: debit another member's account with a recorded consent. This needs a consent record, a mandate, and dispute handling — a separate item if the bank wants it.

### G8. Delivery
- **a (recommended): 3 PRs. The money PR is backend only, as in 3a–3d.**
  1. **G1a:** group link + GLIM (backend + screen).
  2. **G1b:** saving a collection sheet (backend).
  3. **G1b-2:** the save dialog (screen).
- b: one PR. About twice the review size on a money path.

## Changes (with every "a")

### G1a — group link + GLIM
- **V87:**
  - `loans.group_id UUID REFERENCES groups(id)` + index.
  - Drop `glim_accounts` only when empty: `RAISE EXCEPTION 'V87: glim_accounts still has N row(s)…'`. Runbook §9 note.
- **`LoanApplicationRequest.groupId` (optional):** `LoanService.applyForLoan` checks that the group exists and is ACTIVE (`409 INVALID_GROUP_STATE`) and that the customer is an active member (`400 NOT_A_GROUP_MEMBER`). `LoanResponse.groupId`, `groupName`.
- **`GroupService.generateCollectionSheet`:** loans of the group only (`LoanRepository.findByGroupIdAndStatusIn`).
- **`GroupService.getGlimAccounts`:** from the group's loans. Delete `GlimAccount` and `GlimAccountRepository`. Keep the response shape. `CLAUDE.md` Group module updated.
- **Member removal:** refused while the member has an ACTIVE / IN_ARREARS loan through the group (`409 MEMBER_HAS_GROUP_LOAN`). Otherwise their loan would fall off every sheet.
- **Web:**
  - New Loan gets an optional "Group" `app-combobox` of the customer's ACTIVE groups.
  - Loan detail shows the group.
  - Group detail's GLIM tab is renamed "Group Loans"; its data and columns stay the same.

### G1b — save a collection sheet (backend)
- **V88:** `collection_sheets.processed_by`, `teller_session_id`; `collection_sheet_items.payment_method`, `source_account_id`, `repayment_reference`.
- **`CollectionSheet`:** add `@Version` (the column exists) and `processedAt`.
- **NEW `POST /api/v1/collectionsheets/{id}/save` (ADMIN, TELLER):**
  - body `{tellerSessionId?, lines: [{loanId, amount, paymentMethod, sourceAccountId?}]}`.
  - Every line must name a loan on the sheet, each once (`400 SHEET_LINES_INVALID`).
  - The sheet is row-locked; a second save → `409 SHEET_ALREADY_PROCESSED`.
- **NEW `LoanService.repayFromSheet(loan, amount, source, date, reference)`:** pulled out of `makeRepayment` so both share the checks, accrual, allocation and GL posting. Not a self-call through the proxy.
- **Each line's result** is stored on the item (`collectedAmount`, `collected`, method). The audit is `COLLECTION_SHEET` `PROCESSED` with totals per currency, plus each loan's own `REPAYMENT` entry as today.
- **NEW `DELETE /api/v1/collectionsheets/{id}`:** PENDING only.
- **`CollectionSheetResponse`:** gains `status`, `processedAt`, `processedBy`, and per line `collectedAmount` and `paymentMethod`; per-currency totals of collected.

### G1b-2 — save dialog (screen)
- **Group detail Collection Sheet tab:** "Record collections" opens an `app-dialog`:
  - one row per loan: due, amount (prefilled with the due amount), method (Cash / Account), account select for Account;
  - till select for cash lines (the user's open tills in that currency);
  - per-currency totals;
  - a confirm step showing the totals.
- **A PROCESSED sheet** shows the collected column and is read-only.
- **Delete** for a PENDING sheet uses an `alertdialog`.
- **Errors:** the backend's line errors are shown on their rows.

## Verification
- **Commit A** pins today's behaviour on unchanged code, then commit B makes the change:
  - G1a: a sheet lists a member's personal loan; the GLIM list is empty.
  - G1b: there is no save endpoint (404).
- **NEW `GroupCollectionsIT`** (over HTTP + Postgres, with `TillFixture`):
  - a cash + account sheet posts one repayment per loan, and the trial balance is balanced;
  - the till's CASH_IN rows add up to the cash total;
  - one bad line → nothing posted, every error listed;
  - a second save → 409; a save after the meeting date → 409;
  - another cashier's till → 403;
  - an amount of 0 leaves the instalment overdue;
  - an over-outstanding line is refused.
- **`GroupsIT` + new G1a cases:**
  - an application with a group, but not a member → 400;
  - the sheet excludes personal loans;
  - the GLIM list = the group's loans;
  - removing a member with a group loan → 409.
- **V87 refusal test:** a seeded `glim_accounts` row stops the migration.
- **Full build:** `./mvnw clean verify -Pfull-integration` (coverage ≥ 70%, SpotBugs); OpenAPI snapshot reviewed.
- **Web:**
  - `ng test`, lint, build, `check:change-detection`, colour ratchet;
  - visual suite in Docker amd64 (commit A baselines, then B);
  - the save body checked `exact`; axe on the dialog.
- **Docs gate:** api-reference + Postman + `check-doc-copies --write`, `CLAUDE.md` (Group module, Loan module), cba-log cont. 150+.

## Not in G.1
- Reversing a loan repayment (needed to correct a wrong sheet line). It touches accrual, suspense and ECL; a separate item.
- Mandatory group savings, a group's own savings account, center-level sheets.
- Disbursing a group's loans together (bulk disbursal).
- ECL staging that reacts to other members' arrears (B5.5.17 indicators).
