# A.1 — Fixed deposit, recurring deposit and share accounts can be opened, and are answered safely

> Status: approved 2026-12-19 (D1a, D2a, D3a); built in this PR. User: "go A.1". Follows C.3 (#379, `5eb9f25`).
> After approval: copy to `docs/plans/2026-12-19-a1-term-deposit-share-accounts.md`, commit with the PR, fill the C.3 row (`#379 | 5eb9f25`) in `docs/plans/README.md`.

## Context

`/api/v1/fixeddepositaccounts`, `/recurringdepositaccounts` and `/shareaccounts` have never opened an account. Read from the code and migrations on 2026-12-19. Nothing calls these endpoints: no web screen, no test, no demo rows.

1. **Every create fails on NOT NULL columns the entity never fills** (Hibernate inserts an explicit null, so column defaults don't help):
   - **Fixed deposit:**
     - `account_number` is never set.
     - `nominated_annual_interest_rate` (V13, NOT NULL) is unmapped. The entity writes V29's duplicate `nominal_annual_interest_rate` instead.
     - `maturity_instruction` and `deposit_period_type` are written as null.
   - **Recurring deposit:**
     - `account_number` is never set.
     - `recurring_deposit_amount` (NOT NULL) is unmapped. The entity writes V29's duplicate `mandatory_recommended_deposit_amount` instead.
     - `nominated_annual_interest_rate` is also unmapped.
   - **Share:**
     - `account_number` isn't even mapped.
     - `approved_shares` (NOT NULL) is written as null at submission.
     - `share_account_transactions.amount` (NOT NULL) is unmapped. The entity writes V29's `total_amount` instead.
2. **The endpoints return the entity itself**, with its LAZY `Customer` and product.
   - Jackson either fails on the Hibernate proxy (a 500, like collateral before C.1), or, with open-in-view, serialises the customer's decrypted name, email, phone and national ID.
   - The same applies to `GET /shareaccounts/{id}/transactions`.
3. **No submission rules.** Customer KYC, product active, amount within the product's range and term within the product's range are all unchecked. Savings and loans check KYC (`CUSTOMER_NOT_KYC_ACTIVE`).
4. **No state guards.** Any command runs from any state, for example approving a rejected account. An unknown `?command=` throws `IllegalArgumentException`, which is a 500. FD/RD write no audit entry.
5. **The money commands move no money and post no journal:**
   - FD/RD: `activate`, `mature`, `prematureClose`.
   - Share: `activate`, `purchase`, `redeem`.
   - They only flip a status or a share count. Per IFRS 9 §3.1.1, a deposit liability arises when the bank becomes party to the contract and receives the funds. An ACTIVE fixed deposit with no cash behind it is a liability the ledger doesn't hold, and a balance the customer would be told they have.
   - Cash and journals for term deposits and shares are GL posting PR 3 (CLAUDE.md: "Not posting yet: term deposits, shares, treasury").

## Decisions (recommendation first)

- **D1 — the money commands:**
  - **a: refuse them with `501 NOT_BUILT_YET` until PR 3 builds the cash and journal (recommended).** The message names the command and that it moves money.
    - The application side becomes fully usable: submit, approve, reject and read.
    - Nothing can claim to hold money it doesn't.
    - Missing GL posting is a defect, never acceptable behaviour (standing rule).
  - b: build funding + GL now: activation debits a savings account and credits a term-deposit liability; interest accrual; maturity pay-out. This is PR 3 itself, with its own IFRS 9 amortised cost / EIR and CBN decisions. It is several PRs, not A.1.
  - c: leave them flipping status with no money.
- **D2 — account numbers:**
  - **a: database sequences through `common.reference.ReferenceNumbers` (recommended):** `001-FD-0000001`, `001-RD-0000001`, `001-SH-0000001`. Same as loans (`001-LN-`, cont. 104). Gap-tolerant (D1a of 2.1), concurrency-safe, a new `ReferenceKind` each plus V76 sequences.
  - b: `AccountNumberAlgorithmService` (NUBAN-capable). NUBAN is for accounts that receive transfers; term deposits and share accounts don't, and it would need new `AccountType` values.
- **D3 — submission rules:**
  - **a: check them at submission (recommended):**
    - customer KYC ACTIVE → `400 CUSTOMER_NOT_KYC_ACTIVE`, as for savings and loans;
    - product active → `400 PRODUCT_INACTIVE`;
    - FD amount within the product's min/max → `400 AMOUNT_OUT_OF_RANGE`;
    - term within the product's min/max term → `400 TERM_OUT_OF_RANGE`. Terms are compared as dates, `submitted.plus(n, unit)`, so DAYS and MONTHS compare correctly;
    - RD instalment > 0;
    - shares within the product's min/max and ≤ shares not yet issued → `400 SHARES_OUT_OF_RANGE`.
  - b: none (today).

## The change (one PR, branch `fix/a1-term-deposit-share-accounts`)

**Commit A — before (passes on today's code):** NEW `TermDepositShareAccountsIT`, over real HTTP and Postgres. It pins today's result: `POST` of each of the three returns 500, and nothing is stored.

**Commit B — the fix:**

*Schema — `V76__term_deposit_share_accounts.sql`:*
- Sequences `fixed_deposit_number_seq`, `recurring_deposit_number_seq`, `share_account_number_seq`.
- Merge each V29 duplicate into its V13 column, keeping any value, then drop the duplicate:
  - FD/RD: `nominated_annual_interest_rate = COALESCE(nominated_annual_interest_rate, nominal_annual_interest_rate)`, then drop `nominal_annual_interest_rate`;
  - RD: `recurring_deposit_amount` ← `mandatory_recommended_deposit_amount`;
  - share transactions: `amount` ← `total_amount`.
- No reporting view reads these tables (checked).

*Entities:*
- Map the V13 columns. Field names stay `nominalAnnualInterestRate` and `mandatoryRecommendedDepositAmount` (the Mifos API names).
- `accountNumber` added to `ShareAccount`.
- `rejectedOnDate` mapped.
- Defaults: `maturityInstruction = HOLD_AMOUNT_IN_SAVINGS`; `approvedShares = 0`.
- `depositPeriodType` becomes the product's `TermType` enum (`400 INVALID_FIELD` on an unknown value comes free from cont. 102).

*Services (`FixedDepositService`, `RecurringDepositService`, `ShareService`):*
- Number from `ReferenceNumbers` (D2a). Rules D3a.
- `approve`/`reject` only from SUBMITTED → `409 INVALID_ACCOUNT_STATE`.
- Money commands → `501 NOT_BUILT_YET` (D1a).
- FD/RD audit through `AuditValues` (ids, status, amounts — never the entity), as `ShareService` already does.

*Responses:*
- New records `FixedDepositAccountResponse`, `RecurringDepositAccountResponse`, `ShareAccountResponse`, `ShareTransactionResponse`.
- They carry ids, account number, `customerId`, `productId`, product name, status, currency, amounts and dates. **No customer fields.**
- Controllers return them for list, get, submit and commands. An unknown `?command=` → `400 UNKNOWN_COMMAND`.

*Tests:*
- Commit A's IT flips. Submit → 201 with the number and the product's currency; approve; reject; the guard on approving a rejected account; each D3a refusal; each 501; no PII in the body.
- Concurrent submits get distinct numbers.
- Unit tests for the rules and the term comparison.
- `OpenApiSnapshotTest` regenerated (new schemas).

*Docs:*
- `api-reference.html` and Postman for the three resources: the new body, the errors, the 501 commands. Copied to `docs-site/static/`.
- CLAUDE.md modules 19/20/21: as built, D1a, "money commands wait for PR 3". Version rows.
- cba-log entry.
- Plan copied to `docs/plans/` and indexed.

## Not in A.1

- **Z.1** (backend "today" in UTC) and **C.4** (card-service USD defaults) stay next.
- **PR 3** (term deposit and share cash and GL) is the item that lifts D1a's 501.
- **Found, raised:** the platform has two fixed-deposit models.
  - `accounts` rows of `account_type FIXED_DEPOSIT` (on a deposit product, numbered `001-FXD-`);
  - this `fixed_deposit_accounts` module.
  - Which one is the bank's term deposit is a product decision before PR 3.

## Verification

- Commit A: the IT passes on old code with 500s. After B it asserts the new behaviour and fails if the old mapping returns.
- `./mvnw clean verify -Pfull-integration` (coverage ≥ 70 %, SpotBugs); snapshot diff reviewed.
- Gate grep and docs. All 8 required checks green. Merge only on "merge N".

## As built

- As planned, plus:
  - the recurring deposit instalment must also be within the product's min/max deposit amount (the Mifos rule; the plan said only "> 0");
  - share `close` is refused with 501 too (it pays the shares' value out);
  - share `transactions` with any other `type` is `400 UNKNOWN_TRANSACTION_TYPE`.
- The old unit tests had pinned the status flips and the premature-close "penalty" (deposit − deposit × penalty %). They are replaced. The penalty is removed with the money commands: a pre-closure penalty reduces the interest rate, not the principal.
- `-Pfull-integration` 1307/1307, coverage met, SpotBugs 0.
