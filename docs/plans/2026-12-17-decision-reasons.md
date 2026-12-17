> **Status (2026-12-17):** approved (D1a, D2a, D3a); implemented on branch `fix/decision-reasons`. Deviation: an audit entry records `reasonId: null` when no reason was given (the key is always present, not omitted).

# Decision reasons out of the audit log — erasable records (R.1)

> Status: draft 2026-12-17. User: "merge 324, R.1 M.1 S.1" — R.1 = "move each reason onto its own record, which can be erased; the audit entry keeps `reasonGiven`". Raised by #324's commit security review.
> After approval, copy to `docs/plans/2026-12-17-decision-reasons.md` and commit it with the PR. Branch off main **after #326 merges** (it adds V72; this uses V73).

## Context

- **`audit_log` can't erase anything.** It is append-only and kept 10 years.
- **#324 took entities and personal fields out of it, but staff-typed reasons stayed.** Eight decisions still write the text a staff member typed into the audit entry, and a reason can name or describe a person ("customer said her husband took the card", "deceased — per daughter"). Under NDPA 2023 s.24(1)(c) / s.34 (erasure) that text must be removable, and in the audit log it never can be.
- **Two of the calls also print the reason into the application log.**

| Decision | Code | Other copy of the reason today |
|---|---|---|
| Loan reject | `LoanService.rejectLoan` | none |
| Loan write-off | `LoanService.writeOff` | `loans.write_off_reason` |
| Interest waiver | `LoanService.waiveInterest` | none (a loan can be waived more than once) |
| Loan foreclose | `LoanService.foreclose` | none |
| External payment outcome | `ExternalPaymentOutcomeService` | `payments.failure_reason` (RETURNED/FAILED only) |
| Partner suspend | `PartnerService.suspend` | `partner_organizations.suspension_reason` (overwritten next time) |
| Consent revoke | `ConsentService.revoke` | none — the audit entry is the only copy |
| Account hold | `AccountService.placeHold` (string `"amount=… reason=…"`) + 2 `log.info` | `account_holds.reason` |

- **No production database exists**, so existing rows aren't touched (append-only). The runbook §9 go-live note (cont. 99) covers them.

## Design

### 1. `com.cba.audit.DecisionReason` + table `decision_reasons` (V73)
- **Columns:**
  - `id`;
  - `entity_type`, `entity_id`, `action` (the same three values as the audit entry);
  - `reason` (TEXT, null once redacted);
  - `given_by` (AuditorAware), `given_at`;
  - `redacted_at`, `redacted_by`, `redaction_basis`, `redaction_reference`;
  - `version`.
  - Index: `(entity_type, entity_id)`.
- **`DecisionReasonService.record(type, id, action, reason)`:**
  - returns the id, or null for a blank reason;
  - runs in the decision's own transaction (`MANDATORY`), so a rolled-back decision leaves no reason. The audit entry, which is `REQUIRES_NEW`, may then point at a missing id; that matches how audit already records attempts.

### 2. The audit entry keeps a pointer, not the text
- `"reason": text` becomes `"reasonId": <uuid>`, omitted when no reason was given. That is the "reasonGiven" of R.1, plus a way to find the text.
- The hold's string audit becomes `AuditValues` (`holdId`, `amount`, `reasonId`).
- The two `log.info` lines stop printing the reason.
- Operational columns stay (screens show them). Redaction also clears the matching copy.

### 3. Redaction (the "can be erased")
- **Endpoint:** `POST /api/v1/decision-reasons/{id}/redact {basis, reference?}` (ADMIN).
  - `basis` ∈ `DATA_SUBJECT_REQUEST | DPO_INSTRUCTION | RECORDED_IN_ERROR`;
  - `reference` is a ticket number, at most 64 characters.
- **Effect:**
  - `reason := null`, with the redacted fields stamped;
  - the matching operational copy is cleared **only while it still holds the same text**: `loans.write_off_reason`, `payments.failure_reason`, `partner_organizations.suspension_reason`, `account_holds.reason`. This is a JDBC `UPDATE … WHERE id = ? AND col = ?`; the mapping is keyed by entity type and action.
- **Audit:** `DecisionReason/REDACT` with basis, reference and `reasonId`, never the text.
- **Repeats:** already redacted → `409 ALREADY_REDACTED`.

### 4. Reading
- `GET /api/v1/decision-reasons/{id}` and `GET /api/v1/decision-reasons?entityType=&entityId=` (ADMIN).
- Each returns the reason text, or `redacted: true` with who, when and why.

### 5. Web — Audit Log detail sheet
- When an entry's `newValues` has `reasonId`, the sheet shows a **Reason** block. It fetches the reason and shows the text, or "Redacted on … by … (basis)".
- ADMIN gets a **Redact** button, which opens an `app-dialog` with the basis select and a reference field. Success replaces the text in place.

## Decisions (recommendation first)
- **D1 — where reasons live.**
  - **a (recommended):** one `decision_reasons` table for all eight decisions. One erasure path, history kept (waivers repeat, suspensions overwrite), one place for the auditor to look.
  - b: a column on each entity. Four new columns plus a waiver table, eight erasure paths, and the suspension and waiver history lost.
- **D2 — who may read reasons.**
  - **a (recommended):** ADMIN only, the same people who read the audit log; a reason can hold personal data.
  - b: ADMIN and TELLER.
- **D3 — redaction surface.**
  - **a (recommended):** the API plus the Redact button in the Audit Log sheet. The DPO's request is actioned where the reason is read.
  - b: API only.

## Tests
- **`DecisionReasonServiceTest`:**
  - record, and a blank reason returns null;
  - redact clears the text and the matching copy; a changed copy is left alone;
  - redacting twice → 409;
  - an invalid basis is refused.
- **Updated unit tests:** each of the 8 services now asserts `reasonId` in the audit and no `reason`.
- **NEW `DecisionReasonIT`** (HTTP + Postgres):
  - reject a loan, revoke a consent and place a hold, each with a reason holding a unique token;
  - **no `audit_log` row contains the token**, and `decision_reasons` holds it;
  - GET returns it; redact makes it disappear from `decision_reasons` **and** from `account_holds.reason`;
  - the REDACT audit entry has no token.
- **`AuditPersonalDataIT`:** the consent-revoke reason joins the forbidden list (its current `reason` assertion becomes `reasonId`).
- **Web:** the audit-log sheet spec covers the reason shown, the redacted text, the Redact dialog and ADMIN-only behaviour. The visual suite is unchanged (the sheet screenshot has no `reasonId`), or a fixture is added if it does.

## Files
- **New:**
  - `V73__decision_reasons.sql`;
  - `audit/DecisionReason{,Repository,Service,Controller}.java` plus a DTO;
  - the tests above.
- **Changed:**
  - `LoanService`, `ExternalPaymentOutcomeService`, `PartnerService`, `ConsentService`, `AccountService`;
  - web `audit-log.*`, `admin.service.ts`;
  - `docs/api-reference.html` (new section; audit callout), Postman (+ docs-site copies), `docs/integration-runbook.md` §9;
  - CLAUDE.md (Audit module rule);
  - cba-log (cont. 102); `docs/plans/`.

## Verification
1. Backend `clean verify -Pfull-integration`: all tests, JaCoCo ≥ 70%.
2. Web: unit tests, production build, `tokens:check`, the visual suite (Docker amd64) if the sheet changes a screenshot.
3. Gate grep, then api-reference / Postman.
4. CI: 7 required checks; the visual job 3×. Then "merge N".

Effort ≈ half a day.
