# Audit log: record facts, never entities (no personal data)

> Status: merged 2026-12-17 (#324, `5ec8c55`; D1a, D2a). Follow-up decisions: R.1 (reasons), M.1 (maker-checker). User: "merge 323, 1.1 2.1 3.1" — 1.1 = this PR, straight after #323 (finding from #323: `ConsentService.createConsent` wrote the customer's decrypted names into `audit_log`).
> After approval, copy to `docs/plans/2026-12-16-audit-log-personal-data.md` and commit it with the PR.

## Context

- **Rows can never be removed:** `audit_log` is append-only and kept 10 years (CLAUDE.md, Audit module). Anything written there stays.
- **How entities reach it:** `AuditLogService.log(type, id, action, Object old, Object new)` serialises whatever it gets with Jackson. Of 191 calls in 44 classes:
  - **~105 pass a whole object:** 85 `saved` entities, plus `request` DTOs, `result`, `config`, `before`/`after` and a `Map`.
  - **The rest pass strings, enum names or `Map.of` of scalars.** Those are fine.
- **Personal data found or reachable this way:**
  - consents: the customer is nested, with decrypted names. This is the case #323 hit;
  - beneficiaries: names and account numbers;
  - client identifiers: document numbers;
  - client addresses;
  - notes: free text;
  - documents: file names;
  - maker-checker: `commandAsJson`, the whole command;
  - report mailing jobs: recipient emails;
  - hooks: their config, which can hold webhook URLs and API keys;
  - the payment transfer request: its description.
- **Why this is a defect:**
  - **Legal:** it conflicts with data minimisation (NDPA 2023 s.24(1)(c)) and can't be undone later.
  - **Stability:** a whole entity also drags in lazy proxies and anything added to it later. The #323 `\u0000` crash came through exactly this path.
- **No production database exists yet,** so only dev and demo rows are affected.

## Design

### 1. `com.cba.audit.AuditValues` (new)

- **What it is:** an immutable, insertion-ordered map of field name → **scalar**. It serialises as a plain JSON object (`@JsonValue`), so a `Map.of(...)` call converted to it writes **byte-identical JSON**.
  - This matters for the V60 waiver detection query, which reads `new_values->>'scope'`.
- **Allowed values:**
  - `null`, `String`, `Number` (incl. `BigDecimal`), `Boolean`;
  - `Enum` (stored as its name), `UUID`;
  - `LocalDate`/`LocalDateTime`/`Instant`/`OffsetDateTime` (stored as ISO text);
  - a nested `AuditValues`, or a `List` of any of these.
- **Anything else is refused at construction** (`IllegalArgumentException`, naming the field and the class), so an entity can't get in, even at runtime.
- **API:** `AuditValues.of(k1, v1, …)` (up to ~10 pairs), `AuditValues.builder().put(k, v)…build()`, `AuditValues.list(Collection<AuditValues>)`.

### 2. `AuditLogService`

- **Remove `log(…, Object, Object)`.** The compiler then lists every call that passed an object; nothing is left to a runtime check.
- **New overloads:**
  - `log(type, id, action, String old, String new)`: the existing ~269 string values keep their stored shape.
  - `log(type, id, action, AuditValues old, AuditValues new)`.
  - `log(type, id, action)`: for the 38 calls that pass `null, null`, which would otherwise be ambiguous.
- `toJson` stays as it is.

### 3. Call sites (~105)

- **The rule:** record what the action **did**, using ids, codes, statuses, amounts, dates and the names of things the bank configures. Never record personal data or free text written about a person; for those record **which fields were set or changed** (`"changed": ["name", "accountNumber"]`), not their values. The entity's own id is already in `entity_id`.
- **Pattern:** where a service audits the same entity several times, add one private static `auditOf(Entity)` per service, returning `AuditValues`. Otherwise use inline `AuditValues.of(...)`.
- **Representative choices:**

| Source | Records | Never records |
|---|---|---|
| `ConsentService` (3) | consentId, tppClientId, customerId, status, scopes, expiryDate, revoke reason | the customer object, names |
| `BeneficiaryService` (2) | customerId, bank code, active, transferLimit, `changed` | name, account number |
| `ClientExtensionService` (identifier, address) | documentType id, expiry, active; addressType, countryCode, `changed` | document number, street/city/postcode |
| `NoteService`, `DocumentService` | entityType, entityId, length / contentType + size | note text, file name |
| `MakerCheckerService` (3) | actionName, entityName, entityId, status, maker/checker | `commandAsJson` |
| `ReportMailingJobService` (3) | name, reportName, outputType, active, recipient count | email addresses |
| `HookService` (4) | name, type, active, events | config (URLs, keys) |
| `PaymentService` transfer `request` | source/destination account ids, amount, currency | description |
| `LoanService` / `AccountService` `request` | customerId, productId, principal/term, type, currency | — |
| Config services (`TaxService`, `SystemConfigService`, `ProductService`, `ShareService`, `RoleService`, `TellerService`, `CreditBureauService`, `SurveyService`, `FloatingRateService`, `AccountingRuleService`, `ProvisioningCriteriaService`, `LoanExtensionService`, `StandingInstructionService`, `SmsCampaignService`, `CenterService`, `DataTableService`, `EclParameterService`, `AccountNumberAlgorithmService`) | their business fields: names, codes, rates, statuses, ids, counts | nested entities, lazy proxies, message text (SMS campaigns) |

- **Existing `Map.of(...)` audits:** converted to `AuditValues.of(...)` with the same keys and order. `LoanService`'s waiver `LinkedHashMap` becomes `AuditValues.builder()`, with the same keys.

### 4. Existing rows

- They are **not touched.** Rows are append-only (CLAUDE.md: never update or delete `audit_log`), and only dev and demo databases hold any.
- The runbook gets a line for any environment that ran pre-fix code with real data: decide on erasure with the DPO before go-live. It is a legal decision, not a migration.

## Tests

- **`AuditValuesTest`:**
  - scalars, enums, dates and nested values serialise to the expected JSON;
  - a `Map.of`-equivalent gives byte-identical JSON;
  - an entity (`Customer`), a DTO record and an arbitrary object are each refused, with the field named.
- **`AuditLogServiceTest`:** each overload writes the right JSON; the 3-argument form writes nulls.
- **NEW `AuditPersonalDataIT`** (HTTP + Postgres): through the real endpoints, create a customer with known name, email, phone and national ID, then:
  - a beneficiary (name + account number), an address, an identifier (document number), a note;
  - a consent (create + authorise + revoke), a report mailing job (recipient email), a hook with a secret in its config;
  - a maker-checker entry.
  - Then read **every** `audit_log` row written since the start and assert none of those strings appears in `old_values` or `new_values`.
  - It also asserts the rows exist with the expected `action`, so the test can't pass by writing nothing.
- **Existing tests:**
  - about 25 `verify(auditLogService).log(…, any(), any())` become typed (`any(AuditValues.class)` / `anyString()`);
  - assertions that inspected entity arguments now inspect `AuditValues`;
  - `LoanService` waiver tests check the same keys.
- **Full `clean verify -Pfull-integration` (local) + CI:** SpotBugs (only in CI) and the 70% JaCoCo gate.

## Files

- **New:** `backend/src/main/java/com/cba/audit/AuditValues.java`, `AuditValuesTest`, `AuditPersonalDataIT`.
- **Changed:**
  - `audit/AuditLogService.java`;
  - ~30 services (listed in the table) and their unit tests;
  - `docs/integration-runbook.md` (go-live note);
  - CLAUDE.md (Audit module: the rule plus "enforced by type"; replaces the old "never log raw DTOs" advice);
  - cba-log (cont. 99);
  - `docs/plans/` (this plan + README row).
- **API:** no endpoint or parameter change. `GET /api/v1/audits` returns smaller `oldValues`/`newValues`, and their JSON shape is already free-form. Check the api-reference/Postman audit examples and update any that show an entity dump. Run the gate grep.
- **Web:** none. The Audit Log screen pretty-prints whatever JSON is stored.

## Decisions (recommendation first)

- **D1 — how strings are handled.**
  - **a (recommended):** keep a `String` overload. The ~269 string values (status names, `"username=…"`, `"amount=… reason=…"`) don't change shape, so existing rows and new rows read the same and the diff stays reviewable. They were checked in this survey: staff usernames, office/group names, amounts and staff-typed reasons. None is customer personal data.
  - b: everything through `AuditValues`. Uniform, but it rewrites 269 working calls and changes how those rows look.
- **D2 — fields that are personal data.**
  - **a (recommended):** record the field **names** that were set or changed, not the values. An auditor still sees "beneficiary account number changed by X at T", which is what an audit trail is for; the value itself is in the beneficiary table, access-controlled and encrypted.
  - b: record nothing about them. Less useful to an auditor, no safer.

## Verification

1. Backend `./mvnw clean verify -Pfull-integration` (Docker): all tests, `AuditPersonalDataIT`, JaCoCo ≥ 70%.
2. By hand against a local run: create a consent and a beneficiary, open Admin → Audit Log, and check the detail shows ids, status and `changed`, with no names.
3. Gate grep; api-reference/Postman audit examples checked.
4. CI green (SpotBugs, OWASP, all 7 required checks); visual 3× (web is untouched, but it is a required gate), then "merge N".

Effort ≈ 1 day.

## As built (2026-12-17)

- **As planned:** `AuditValues` + three `AuditLogService.log` overloads (text, `AuditValues`, none); no `Object` overload, so the compiler listed every entity call.
  - 38 `null, null` calls became the 3-argument form and 17 `Map.of` became `AuditValues.of` with the same keys, by script.
  - The ~70 entity calls became per-service `auditOf(Entity)` helpers, generated from each entity's scalar fields (references → `…Id`, child lists → ids or small field lists) and then reviewed field by field.
- **Added during the work:**
  - `AuditValues.text(s)`: 6 calls had a text old value and an object new value; it keeps the old value a JSON string, so those rows are byte-identical.
  - `AuditValues.changedFields(name, before, after, …)`, for D2a.
  - `LocalTime` allowed (cashier shift hours).
- **More found than the survey listed:**
  - `Hook.secretKey` and `payloadUrl` (secrets) were in every hook create/update entry;
  - guarantors' names, email, mobile and address;
  - free text in collateral, standing order and cash-transaction descriptions, SMS campaign messages and loan application notes.
  - All are now excluded or listed in `changed`.
- **Kept in for auditors:** role permission codes (security-relevant), provisioning bands and percentages, floating-rate periods, product GL links and charge ids.
- **Found by `AuditPersonalDataIT`:**
  1. **The test profile had no cache type.** Spring Boot picked Redis (on the classpath), so every `@Cacheable` lookup failed in ITs. No IT had reached one: beneficiary create → `TenantService.getTenantByCode`. Fixed with `spring.cache.type: simple` in the test profile.
  2. **In production, a Redis outage failed every tenant lookup** (account opening, transfers, beneficiaries), because Spring's default cache error handler rethrows. Fixed by the new `config.CacheConfig`: a failed read or write is a miss; a failed evict or clear still fails its request, because the cache has no expiry and a stale tenant entry would otherwise outlive the outage. Covered by `CacheConfigTest`, which runs real Spring caching over a failing cache.
  3. **Maker-checker identities come from the request:** `madeByUserId` in the body (missing → 500), `checkerUserId` an optional parameter, and no check that the maker isn't the checker. So the two-person rule can be spoofed. **Raised for a decision, not fixed here:** it needs an identity model for those UUID columns.
- **Docs:**
  - api-reference: the audit callout claimed personal data was masked, which wasn't true; it now says what entries hold, with an example.
  - Runbook §9: go-live note (DPO decision on pre-fix rows; rotate hook secrets) and the Redis-outage behaviour.
