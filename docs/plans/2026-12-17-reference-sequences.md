# 2.1 — References from database sequences, not the clock or memory

> **Status (2026-12-17):** **merged** — PR A #329 `ad6199d`, PR B #330 `c60fc9b`. Approved D1a, D2a, D3a, D4a. PR A (references; branch `fix/reference-sequences`, #329) implemented; PR B (card reversal matching by DE90; branch `fix/card-reversal-matching`) implemented — its guard is keyed on reversal STAN + the original it reversed (`reversal_of`), not on DE7, because a 0401 repeat carries a new DE7. Deviations: the bulk-import scenario did **not** fail on main (each row takes more than a millisecond), concurrent transfers did (duplicate `PAY-`); the IT runs 6 threads (Hikari's default pool is 10); V74's `setval` is checked by "never a demo number" instead of a seeded row; **D4a changed after the commit security review: card numbers and DPANs keep SecureRandom account digits (a sequence would let card numbers be enumerated), with the Luhn check digit and a redraw on a hash clash — no `card_number_seq` / `token_number_seq`.** CodeQL: the sequence name is bound, not concatenated.

> User: "2.1" (agreed order after #328/#327: "2.1 database sequences for references").
> After approval, copy to `docs/plans/2026-12-17-reference-sequences.md` and commit it with the PR.

## Context

**The problem.** Business references are built from `System.currentTimeMillis()`, from an in-memory counter, or from a few random characters. Many of them sit on `UNIQUE` columns. Two writes in the same millisecond, a restart, or enough volume give a duplicate, and the insert fails with a 500.

**Concrete failures today:**
- **Bulk import** creates customers and loans in a tight loop. Rows written in the same millisecond collide on `customers.external_id` / `loans.loan_account_number` (both UNIQUE).
- **The nightly standing-orders job** makes transfers in a loop, each with `"PAY-" + millis` on UNIQUE `payments.reference_number`.
- **Loan numbers** are `001-LN-` + `millis % 10,000,000`. They repeat every ~2.8 hours, not only within the same millisecond.
- **Fraud cases** use a static `AtomicInteger` starting at 1000. Every restart issues `CASE-001000` again on UNIQUE `fraud_cases.case_number`.
- **card-service bureau batches** use `CBA-<date>-` + an in-memory counter starting at 1. A restart on the same day repeats a UNIQUE `batch_ref`.
- **External payments** use `EXT-` + 8 hex characters (32 bits) on the same UNIQUE column. Collisions become likely after about 77,000. That reference is also the gateway's idempotency key.
- **Teller cash** uses `CASH-` + 12 hex characters (48 bits) on UNIQUE `cash_transactions.reference_number`. It is safe for years at most banks' volume, but still a lottery.
- **Not unique, but read by people:** `TXN-` + millis on transactions and `CHD-/CDB-/CRV-/HLD-` + millis on holds. Two deposits in the same millisecond share a reference, and a teller searching it finds both.

**Two more defects found while tracing these (decisions D3, D4):**
- **Card reversals match by card + STAN only.**
  - The "already reversed" guard (`existsByCardIdAndStanAndMti(card, stan, "0400")`) looks across all time.
  - The original is "the newest row with that STAN".
  - STANs are 6 digits, each terminal has its own counter, and they wrap around. So a second terminal, or a later day, can be refused as already reversed, or can reverse the wrong transaction.
  - ISO 8583 identifies the original by DE90: original MTI, STAN, transmission date/time (DE7), acquirer and forwarding IDs.
  - fep forwards neither DE41 (terminal ID) nor DE7.
- **BaaS-issued card numbers** (`CardService.issueCard` overload) are BIN + 8 random digits, with **no Luhn check digit**. They collide on UNIQUE `pan_hash` after about 12,000 cards, and any terminal or network that checks Luhn rejects them.

**Outcome.** Every reference that must be unique comes from a PostgreSQL sequence. It can't repeat, needs no lock, and survives restarts and multiple pods.

## Design

### 1. Backend — `common.reference.ReferenceNumbers` (one bean)
- `String next(ReferenceKind kind)` → `SELECT nextval('<kind's sequence>')`, formatted with the kind's prefix and width.
  - It runs in the caller's transaction. A sequence never rolls back, so a refused request leaves a gap (D1).
  - JDBC `queryForObject` on the shared `DataSource`.
- **`ReferenceKind`** (enum: sequence, prefix, width):

| Kind | Format (D2) | Replaces (file) |
|---|---|---|
| CUSTOMER | `CUST-%06d` | `CustomerService:32` millis |
| LOAN | `001-LN-%07d` | `LoanService:792` millis % 1e7 |
| PAYMENT | `PAY-%06d` | `PaymentService:115` millis |
| EXTERNAL_PAYMENT | `EXT-%08d` | `PaymentService:399` 8 hex |
| TRANSACTION | `TXN-%08d` | `AccountService:972` millis |
| HOLD | `{CHD,CDB,CRV,HLD}-%08d`, one sequence | `AccountService:395/503/633/774` millis |
| CASH | `CASH-%08d` | `TellerService:247/282` 12 hex |
| FRAUD_CASE | `CASE-%06d` | `FraudAlertService:57` AtomicInteger |

- Widths match today's demo data (`CUST-000001`, `001-LN-0000001`, `PAY-000001`); numbers grow past the width rather than wrap.
- **Unchanged on purpose:**
  - `REV-<original>`, `RET-<ref>`, `DISB-`, `FXREV-`, `RRR-` are derived from an existing reference.
  - `INT-…-<account id>` is per account per run and already unique.
  - Consent IDs (`ob-` + 72 random bits) must stay unguessable, so not sequential.
  - Account numbers (`AccountNumberGenerator`, NUBAN) already use a locked counter row, and that works.

### 2. Migration `V74__reference_sequences.sql`
- `CREATE SEQUENCE IF NOT EXISTS` one per kind.
- `setval` to the highest number **already used in the new format** (`'^CUST-[0-9]{1,7}$'` etc.), so a dev/docker database with demo or older rows never gets a repeat.
  - Old millisecond numbers are 13 digits and can never equal a new number below 10^7, so they're excluded from the max.
  - Old loan numbers *are* 7 digits, so the loan sequence starts after the highest of them.
- No production database exists, so production starts right after the demo rows.

### 3. card-service (V25)
- **Bureau batch:** `CBA-<date>-%06d` from sequence `bureau_batch_seq` (global, not per day). It is unique whatever the date and restarts.
- **BaaS card numbers (D4a):** BIN (8 digits from the product) + 7 digits from `card_number_seq` + **Luhn check digit** = 16 digits.
  - New `card.Luhn` (`checkDigit`, `isValid`).
  - DPANs (`TokenService.generateDpan`) keep the PAN's last 4 for display. One of the free random digits is chosen so the DPAN passes Luhn too.
- **Terminal simulator:** STAN from `terminal_stan_seq` (`MAXVALUE 999999 CYCLE`, as ISO wraps). RRN = `yDDDhh` + the 6-digit STAN, replacing millis.

### 4. Card reversal matching by DE90 (D3a — separate PR B, same task)
- **fep:** `CardServiceClient.authorize` already sends the terminal. It now also sends **`transmissionDateTime` (DE7)**. `reverse` sends `terminalId` (DE41) and DE7. Hand-built bodies, so `CardServiceClientTest` asserts the new fields.
- **card-service:**
  - `authorization_log.transmission_datetime` (V26, text MMDDhhmmss, nullable for old rows).
  - **Original** = card + DE90 STAN + DE90 transmission date/time when DE90 is well formed. Otherwise card + STAN + terminal, newest within 7 days (the hold lifetime).
  - **"Already reversed" guard** = a 0400 with the same card + reversal STAN + terminal + DE7. Old rows without DE7 match on card + STAN + terminal.
  - The `reversed_amount` cap and row lock (cont. 63) stay as they are.
- **Tests:**
  - same STAN on two terminals: both authorise, each reversal reverses its own;
  - same STAN days apart: the second reversal is not refused;
  - a retry of the same 0400: idempotent no-op;
  - DE90 present: picks the exact original even when a newer row shares the STAN.

## Decisions (recommendation first)
- **D1 — how numbers are made.**
  - **a (recommended):** PostgreSQL sequences. No lock, so concurrent payments don't queue behind one row, and safe across pods. They leave a gap when a transaction rolls back. None of these references is a tax document that must be gap-free; gaps are already normal for account numbers (`REQUIRES_NEW`).
  - b: a locked counter row per kind, gap-free. Every payment and posting would serialise on one row, which is the bottleneck a bank's busiest path can't have.
- **D2 — formats.**
  - **a (recommended):** keep today's prefixes, padded to the demo data's width. Screens, search ("part of the customer number") and docs stay valid.
  - b: one uniform 10-digit width. Every example in api-reference and Postman changes for no gain.
- **D3 — card reversal matching.**
  - **a (recommended):** fix in this task as PR B. It's a money-path defect found while tracing references (your rule: no deferred fixes). Its own PR keeps the review of the card money path separate from mechanical reference changes.
  - b: its own item after 3a-3b.
- **D4 — BaaS card numbers.**
  - **a (recommended):** sequence + Luhn (and Luhn-valid DPANs). A card number that fails Luhn is refused by terminals and networks before it ever reaches us.
  - b: leave random. Collisions after ~12,000 cards, and invalid numbers.

## Tests
- **Backend:**
  - `ReferenceNumbersTest` (format per kind, width growth).
  - NEW **`ReferenceNumbersIT`**: 20 threads × 10 customers, loans, transfers and teller cash concurrently, all succeed with distinct numbers.
  - **Bulk import of 200 customers + 50 loans** in one request: 0 failures. Fails on main today (same-millisecond collisions); proven before the fix.
  - Fraud case numbers distinct across two `FraudAlertService` instances (simulated restart).
  - `setval` honoured: a seeded `CUST-000500` row means the next number is `CUST-000501`.
- **card-service:**
  - `LuhnTest`;
  - BaaS issue of 500 cards: all Luhn-valid, all distinct;
  - two bureau jobs, with a bean restart between them, give distinct `batch_ref`;
  - simulator STAN from the sequence.
- **PR B:** the reversal scenarios above (card-service IT + fep unit tests).
- Updated unit tests that asserted `CUST-`/`PAY-` millis shapes.

## Files
- **Backend:**
  - new `common/reference/ReferenceNumbers.java`, `ReferenceKind.java`, `V74__reference_sequences.sql`;
  - changed `CustomerService`, `LoanService`, `PaymentService`, `AccountService`, `TellerService`, `FraudAlertService`.
- **card-service:**
  - new `card/Luhn.java`, `V25__reference_sequences.sql`;
  - changed `BureauService`, `CardService`, `TokenService`, `terminal/Iso8583Builder` (+ `TerminalSimulatorService` if it holds the STAN).
- **PR B:** fep `CardServiceClient`, `AuthorizationHandler`, `ReversalHandler`; card-service `CardAuthorizationController`/DTOs, `CardAuthorizationService.reverse`, `AuthorizationLogRepository`, `V26__authorization_transmission_datetime.sql`.
- **Docs:**
  - api-reference + Postman examples that show millisecond refs (+ docs-site copies);
  - CLAUDE.md (a "references come from `ReferenceNumbers`" rule, card notes);
  - cba-log cont. 104 (+105 for PR B);
  - `docs/plans/`.

## Verification
1. Backend `clean verify -Pfull-integration` (in a worktree; IDE race) — all green, JaCoCo ≥ 70%.
2. card-service `-Pfull-integration`, fep `clean test`.
3. Gate grep; api-reference/Postman examples updated; OpenAPI snapshots unchanged (no endpoint change in PR A; PR B changes only internal request bodies).
4. CI: **8 required checks** (FEP gate now included); web is untouched, so no visual job is needed. Then "merge N".

Effort: PR A ≈ half a day; PR B ≈ half a day.
