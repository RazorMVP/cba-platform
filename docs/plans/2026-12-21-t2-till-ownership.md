# T.2 — a till session belongs to its cashier

> Status: approved 2026-12-21 (D1a–D4a, all recommendations). User: "go T.2" (after the automated security review of PR 3a flagged `TellerService.recordTermDepositCash`: medium, a teller session isn't bound to the caller). One PR, `fix/t2-till-ownership`, before GL posting PR 3b. After approval: copy to `docs/plans/2026-12-21-t2-till-ownership.md`, commit with the PR, add a plans README row (and fill 3a's row: `#391 | 59a3060`).

## Context

Any ADMIN or TELLER can put cash through **any** open till session by naming its id. That's true of all three cash paths: counter cash (`TellerService.recordCashTransaction`, `POST /tellers/{id}/sessions/{sid}/transactions`), loan cash (`recordLoanCash`, from repayment, foreclosure and charge payment with `paymentMethod CASH`) and term-deposit funding (`recordTermDepositCash`, PR 3a). Opening and settling a session have the same gap. Also, `cash_transactions.created_by` is never filled, so no cash row records who posted it.

Why it matters: till accountability is the control on cash. Each cashier counts their own drawer at close, and any over or short is booked against that session (`EXPENSE_CASH_OVER_SHORT`). If anyone can post through someone else's till, a shortage can't be traced to a person, and the evidence of who handled the cash is gone. (CBN Risk-Based Cash Management and the Code of Corporate Governance expect cash custody to be individual and dual-controlled; this is the audit trail behind that.)

Why the suggested one-line fix doesn't work: a session belongs to a `Cashier`, whose `staff_id` is **free text** (the web form asks for "e.g. STF-0042"). The signed-in user is a `PlatformUser`, which already has a `staff` link (`platform_users.staff_id`, Fineract's `m_appuser.staff_id` design). Nothing ties a cashier to a real staff record, and the web can't link a user to a staff record at all: the create request takes `staffId`, but the web form doesn't send it, and there's no update endpoint.

Read from the code on 2026-12-21:
- `AuditConfig.auditorAware`: identity = JWT `preferred_username`, else `sub`; dev bypass = `dev-bypass-admin`.
- Demo data: Keycloak demo users sign in as `admin@cba.com` / `teller@cba.com`, but the `platform_users` rows (V6) are `admin` / `teller1` with placeholder `keycloak_id`s. No demo staff, tellers or cashiers.
- Tests insert cashiers by SQL with `staff_id 'it-cashier'` (`LoanGlPostingIT`, `BankCurrencyDefaultsIT`).

Outcome: only the cashier's own user can put cash through their till. Each cash row and session records who did what. Cashiers are real staff records, and admins can link users to staff from the Users screen.

## Decisions (recommendation first)

- **D1 — who may post cash in a session** (counter, loan, term deposit): **a: only the user linked to the session's cashier (recommended)**. A supervisor who needs cash moved asks the cashier, or opens their own till. An admin override would bring the gap back for the most powerful accounts, and those are the ones an auditor looks at first. · b: the cashier or any ADMIN.
- **D2 — who may open and close a session:** **a: the cashier, or an ADMIN (recommended)**. A head teller issues the opening float and closes an abandoned till at day end. Both are recorded (`opened_by`, `closed_by`), and a close by someone other than the cashier is audited as such. · b: the cashier only, so a till left open when a teller goes home can't be closed until they return.
- **D3 — how the caller is found:** **a: Keycloak `sub` → `platform_users.keycloak_id`, else `preferred_username` → `username` (recommended)**. `sub` is the stable identity for users made through `UserService`; the username fallback covers older rows. V78 renames the two demo users to the names Keycloak signs them in with (`admin@cba.com`, `teller@cba.com`), but only while they still have their demo ids and placeholder Keycloak ids. · b: username only, which breaks if a username is changed in Keycloak.
- **D4 — cashiers that aren't real staff** (free-text `staff_id` from before T.2): **a: fail closed (recommended)**. Their sessions refuse cash with `403 CASHIER_NOT_LINKED` until the cashier is reassigned to a staff member; nothing is guessed from text (same approach as maker-checker's `UNVERIFIED_MAKER`). From now on, assigning a cashier needs an existing, active staff id. · b: try to match the text to a staff name or email, which can pick the wrong person.

## Changes

**Backend**
- NEW `teller.TillOperator` (one place): `current()` resolves the caller's `PlatformUser` (D3) and its staff; `requireCashier(session)` → `403 USER_NOT_LINKED` (no platform user, or one with no staff), `403 CASHIER_NOT_LINKED` (D4), `403 SESSION_NOT_OWNED`; `requireCashierOrAdmin(session)` for open and close (D2). Caller identity comes only from the security context, never from the request.
- `TellerService`: `recordCashTransaction`, `recordLoanCash`, `recordTermDepositCash` → `requireCashier`; `openSession`, `closeSession` → `requireCashierOrAdmin`. All three cash paths set `CashTransaction.createdBy` to the actor. `assignCashier` checks the staff exists and is active (`400 STAFF_NOT_FOUND`, `STAFF_INACTIVE`). `CashierResponse` gains `staffName`. `CashTransactionResponse` gains `createdBy`. `SessionResponse` gains `openedBy` and `closedBy`.
- V78:
  - `teller_sessions.opened_by` / `closed_by` (text).
  - Unique partial index on `platform_users.staff_id`, so a staff record has at most one user. The migration fails loudly if duplicates exist, never picks one.
  - Demo user rename (D3).
- `PUT /api/v1/users/{id}/staff {staffId | null}` (ADMIN): link or unlink a user and a staff record (`409 STAFF_ALREADY_LINKED`; audited with ids only). `UserResponse` gains `staffId` and `staffName`. The existing create request already takes `staffId`.

**Web**
- Users: create dialog gets an optional Staff `mat-select` (active staff, `AdminService.getStaff`); list column "Staff"; row action "Link staff" (`app-dialog`, select or "None").
- Teller detail, "Assign cashier": the free-text Staff ID becomes a staff select; cashier rows show the staff name.
- The five new error codes are explained in plain words where tills are used: teller detail (cash, open, settle), and loan repayment, foreclosure and charge payment dialogs when paying in cash.

## Reuse

- `config.AuditConfig.auditorAware` (actor name), `CustomerAccess`'s JWT `sub` read, `PlatformUserRepository.findByKeycloakId` / `findByUsername`, `StaffRepository`.
- `CbaException.forbidden`; `AuditValues`.
- Web: `app-dialog`, Material select with `provideFormFieldDefaults()`, `AdminService.getStaff`.

## Tests

- **Commit A** pins today's behaviour in a new `TillOwnershipIT`: a second user posts cash through another cashier's session and succeeds; `created_by` is null.
- **Commit B** flips it, over HTTP + Postgres:
  - another user is refused (`SESSION_NOT_OWNED`) on counter, loan and term-deposit cash;
  - an ADMIN can't post but can open and close, and `closed_by` is recorded;
  - a free-text cashier is refused (`CASHIER_NOT_LINKED`); assigning one needs a real staff id;
  - the user–staff link endpoint and the one-user-per-staff rule work;
  - `created_by` is set on each path.
  The second identity is made the way `MakerCheckerIT` does it.
- `LoanGlPostingIT` and `BankCurrencyDefaultsIT` till fixtures get a staff record linked to the `dev-bypass-admin` user. `TellerServiceTest` gets updated mocks.
- Web: unit specs for the users and teller-detail changes. `admin-users` (v1, v2) and the create-dialog baselines change → regenerate in Docker amd64 (`npm run e2e:visual:update`) and review every PNG diff. The link request is checked with `expectRequest`.
- `./mvnw clean verify -Pfull-integration` (coverage ≥ 70 %, SpotBugs); `ng test`; `ng lint` unchanged; docs gate; all 8 required checks green; merge only on "merge N".

## Docs

- api-reference + Postman (and docs-site copies): teller endpoints (403 codes, `openedBy`/`closedBy`/`createdBy`/`staffName`), cashier `staffId` rule, NEW `PUT /users/{id}/staff`.
- CLAUDE.md modules 9 and 12 + backend/web version rows; cba-log cont. 133.
- `docs/integration-runbook.md` §9 go-live note: link every teller's user to their staff record and reassign free-text cashiers before opening tills.

## Raised, not in T.2

- Local docker under the dev bypass: everyone is `dev-bypass-admin`, so till cash works only after that user is linked to the cashier's staff (one SQL line, in the runbook). The same limit as maker-checker locally.
