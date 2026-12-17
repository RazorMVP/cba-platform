# Customer name search through a blind index

> Status: approved 2026-12-16 (D1a, D2a, D3a — the recommended options, as named in the design text); merged #323 (`987df0e`) (see "As built" at the end). User: "go blind-index" (decision 2.1 of 2026-12-16: customer-number search shipped in 3a-3a #320; a blind-index name search is owed straight after).
> After approval, copy to `docs/plans/2026-12-16-customer-name-blind-index.md` and commit it with the PR.

## Context

- **Names can't be searched today.** `customers.first_name_encrypted` / `last_name_encrypted` are Jasypt ciphertext with a random salt and IV (`common/crypto/FieldEncryptor`). The same name encrypts differently every time, so SQL can't compare it.
- **Current workarounds:**
  - The staff Customers list search (`GET /customers?search=`, `CustomerService.listCustomers`) matches only the customer number (`external_id`). The screen says so.
  - The global search (`GET /search`, `search/SearchService.searchClients`) also matches only `external_id`, and returns `entityName = null`.
- **What tellers need:** to find a customer by name ("Adebayo", "ade", "Ngozi Okafor") without decrypting every row.
- **The standard answer is a blind index:** a keyed hash (HMAC) of each normalised name word, stored next to the ciphertext. A search hashes the typed words the same way and compares hashes. The database never holds a readable name, and the key needed to make or test hashes lives outside it.

## Design

### Index value

- **Where:** new column `customers.name_index text[] NOT NULL DEFAULT '{}'` with a GIN index. Migration V71.
- **Not exposed to reports:** `reporting.customers` (V66) lists its columns explicitly, so the report sandbox never sees the new column.
- **Normalise** `firstName + " " + lastName`:
  1. NFKD; drop combining marks, so Yoruba/Igbo tone marks and accents match: `Adébáyọ̀` → `adebayo`;
  2. lower case (`Locale.ROOT`);
  3. drop apostrophes: `O'Neil` → `oneil`;
  4. split on anything that isn't a letter or digit: `Adebayo-Ogunleye` → `adebayo`, `ogunleye`;
  5. de-duplicate.
- **Tokens per word** (D1a):
  - `w:<word>` for the whole word, so 2-letter names like `Li` or `Ng` still match;
  - `p:<prefix>` for each prefix of 3 letters or more, up to the word or 12 letters, so `ade`, `adeb` … `adebayo` match.
- **Each token is stored as** `base64url(HMAC-SHA256(key, "cba-name-v1|" + token))`, cut to 16 bytes. 128 bits makes accidental collisions practically impossible, and it keeps the row small.
- **Padding:** the set is shuffled and padded with random 16-byte values to a fixed 64 entries (D1a). A database copy then doesn't reveal how long a name is or how many words it has. Random padding can never match a search.

### Writing the index

- **`customer.CustomerNameIndex`** (`@Component`): holds the key and implements `normalise`, `tokens(first, last)` → `String[]`, `queryTokens(text)` and `keyCheckValue()`.
- **`customer.CustomerNameIndexListener`** (`@Component`, `@EntityListeners` on `Customer`):
  - `@PrePersist` / `@PreUpdate` recompute `nameIndex` from the decrypted names;
  - every JPA write is covered (create, profile update, bulk import via `createCustomer`), and a future writer can't forget it;
  - same Spring-bean listener pattern as `account/TransactionBalanceListener` (Boot gives Hibernate its bean container).
  - If the IT shows Hibernate doesn't write a `@PreUpdate` change, the fallback is an explicit call in `CustomerService.createCustomer/updateCustomer`, the only two places names are set.
- **`Customer.nameIndex`:** `@JdbcTypeCode(SqlTypes.ARRAY) String[]`. It is not in `CustomerResponse`; the MapStruct mapper ignores it (`@Mapping(target = "nameIndex", ignore = true)` on `toEntity`).

### Key (D2a)

- **Property:** `cba.encryption.name-index-key` / env `CUSTOMER_NAME_INDEX_KEY`. It is separate from `ENCRYPTION_KEY`.
  - Why separate: a database copy plus the index key gives an attacker equality checks, and with a name dictionary the names themselves. Without the key, a database copy shows only which customers share a name token.
- **Startup check:** same pattern as `PartnerJwtService.checkSecret`.
  - It refuses to start if the key is missing, under 32 bytes, or a known public value.
  - `cba.encryption.allow-dev-name-index-key` (dev / docker / test profiles only) lets local runs use a public dev key.
- **Set in:**
  - `application.yml`, prod profile `${CUSTOMER_NAME_INDEX_KEY}`;
  - k8s `backend-secret` placeholder;
  - `docs/integration-runbook.md` §9 (generate with `openssl rand -base64 48`; how rotation works).

### Fill and rotate

- **`CustomerNameIndexRebuilder`** (`ApplicationRunner`):
  - compares a key check value, `HMAC(key, "cba-name-index-check")` (like a KCV, it reveals nothing about the key), with the one stored in `global_configurations` (`customer-name-index-kcv`);
  - when it is missing (first deploy) or different (rotated key), it rebuilds every customer's index;
  - the rebuild runs in batches of 500 under a Postgres advisory lock, so pods don't race;
  - each batch decrypts through `CustomerRepository` and writes `name_index` alone with one JDBC `UPDATE`. It deliberately does not use JPA save, so `version`, `updated_at` and `updated_by` don't change: a re-index isn't a customer change;
  - then it stores the new KCV and logs counts only.
- **Seed rows** (`DEMO_ENC:`) decrypt through the existing pass-through and get indexed the same way.
- **Gap during a rotation:** a search can miss customers until the rebuild finishes. It runs before the app reports ready, so a rolling deploy keeps old pods serving.

### Searching

- **`CustomerService.listCustomers(kycStatus, search, pageable)`:** `search` matches the customer number (as today) **or** names.
  - Every typed word must match (AND).
  - A word under 3 letters must be a whole word (`w:`); 3 or more letters match as a prefix (`p:`).
  - Implemented as native queries in `CustomerRepository` (with and without `kyc_status`, each with a `countQuery`):
    `external_id ILIKE :like ESCAPE '\' OR (cardinality(:tokens) > 0 AND name_index @> CAST(:tokens AS text[]))`.
    Two queries, not one with `:kyc IS NULL`: a null enum parameter is untyped on Postgres. That is why cont. 96 used derived queries.
  - `%` and `_` are escaped for the number match, as `Containing` does today.
- **Global search `searchClients`:** the same two conditions, and it returns `entityName` = the decrypted "First Last" via `FieldEncryptor` (D3a; it returned null before). Still capped at 20 rows.
- **Web, customers list:**
  - label "Search by name or customer number";
  - placeholder "e.g. Adebayo or CUST-000123";
  - hint "Whole names, or the first 3+ letters".
  - No request change: the `search` param is the same.

## Files

- **Backend:**
  - `customer/Customer.java`
  - new `customer/CustomerNameIndex.java`, `CustomerNameIndexListener.java`, `CustomerNameIndexRebuilder.java`
  - `CustomerRepository.java`, `CustomerService.java`, `CustomerMapper.java`
  - `search/SearchService.java`
  - `application.yml`
  - `db/migration/V71__customer_name_index.sql`
- **Infra and docs:**
  - `infrastructure/k8s/secrets/` backend secret placeholder
  - `docker-compose.yml`: nothing needed; the docker profile allows the dev key
  - `docs/integration-runbook.md` §9
- **Web:** `operations/customers/customers-list.html` (+ spec), the visual baselines for `customers-list` (label text only).
- **API docs:**
  - `docs/api-reference.html` + docs-site copy: `GET /customers` `search` description; `GET /search` CLIENTS matches names and returns `entityName`;
  - Postman (+ copy): same descriptions.
- **Snapshot and logs:** `backend/docs/openapi-snapshot.yaml` (param description); CLAUDE.md (Customer module, Field Encryption, API rule), cba-log cont. 98.

## Tests

- **`CustomerNameIndexTest` (unit):**
  - normalisation: tone marks, hyphen, apostrophe, case, digits;
  - tokens: whole-word and 3+-letter prefixes, the 12-letter cap, de-duplication;
  - always 64 entries;
  - same input + key gives the same real tokens; another key gives none in common;
  - query rules for 1–2-letter words;
  - key check: missing / short / public refused, dev flag allowed.
- **`CustomerNameSearchIT`** (HTTP + Postgres; extends the `ListFiltersIT` approach):
  - customers created through `POST /customers` are found by whole name, prefix, both names, any case, accent-free spelling and with a KYC filter;
  - a profile update moves the index (the old name no longer matches);
  - a KYC command keeps it;
  - `%` matches nothing;
  - 2-letter whole names match;
  - `GET /search?resource=CLIENTS` returns the name;
  - **the database holds no clear name:** `name_index` contains no plaintext word.
- **Rebuilder IT:** rows inserted by JDBC without an index are indexed on rebuild, and `version`/`updated_at` are unchanged. With a changed key the KCV differs and the rows are re-indexed. Run twice it is a no-op.
- **Web:** spec for the label; visual e2e search test types a name (the mock ignores the query string, so the request param is asserted with `expectRequest`).

## Decisions for you (recommendation first)

- **D1 — what matches.**
  - **a (recommended):** whole words **and** prefixes of 3+ letters, padded to a fixed 64 entries.
    - Tellers often have only part of a name, or one spelled from a phone call. "ade" finding Adebayo, Adeola and Adewale is what makes the search usable at a counter.
    - Prefixes reveal more equality (customers sharing "ade…"), but the padding hides name length. Without the key, nobody can tell which hash is which prefix.
  - b: whole words only. Less leakage and a smaller index, but "Adebay" or "Ade" finds nothing, so tellers fall back to the customer number.
  - Not offered: sound-alike matching (Soundex). Its hashes map many names to one value and leak far more; a later option if wanted.
- **D2 — the key.**
  - **a (recommended):** its own secret, `CUSTOMER_NAME_INDEX_KEY`. The app won't start in prod without it, and the index rebuilds itself when the key changes.
    - Key separation is the point of a blind index. A leak of the encryption key shouldn't also hand over searchable hashes, and either key can rotate without touching the other.
  - b: derive it from `ENCRYPTION_KEY` (HKDF). One secret fewer to deploy, but one leak exposes both, and rotating one rotates both.
- **D3 — global search.**
  - **a (recommended):** `GET /search` matches names too and returns the name, in this PR. It has the same gap, and the standing no-deferral rule applies.
  - b: Customers list only.

## Verification

- Backend: `./mvnw clean verify -Pfull-integration`, which runs all ITs and the JaCoCo 70% gate; OpenAPI snapshot regenerated and reviewed.
- Web: `ng test`, build, lint (no new errors), `tokens:check`, `check:change-detection`; visual suite in Docker, where only the `customers-list` label changes (v1 + v2).
- By hand against the docker stack: create "Adébáyọ̀ Ogunleye", then search `ade`, `ogun lE`, `adebayo ogunleye`, `li`. Then `SELECT name_index FROM customers` shows 64 opaque values per row.
- Gate grep: `GET /customers` and `GET /search` descriptions changed → api-reference + Postman updated. CI green, visual 3× before "merge N".

Effort ≈ 1.5–2 days.

## As built — differences from the plan

- **Column type `VARCHAR[]`, not `text[]`.** Hibernate binds a Java `String[]` as `varchar[]`, and PostgreSQL has no `@>` between `text[]` and `varchar[]` (the first IT run failed with "operator does not exist"). The global search's JDBC query casts its `string_to_array` to `varchar[]`; the rebuilder binds `createArrayOf("varchar", …)`.
- **Key check value in its own one-row table `customer_name_index_state`,** not `global_configurations`: that table is listed and editable on the admin Global Config screen.
- **JPQL, not native SQL, for the list search:** `array_includes(c.nameIndex, :tokens)` (Hibernate 6.4+, we run 6.6.53) keeps Spring's `Pageable` sort working with property names (`createdAt`); native SQL would have ordered by a column called `createdAt`. Because every array includes the empty array, queries with no tokens keep the number-only derived queries.
- **No `mat-hint` on the search field:** in the flex toolbar a hint pushes the field below the KYC tabs. The placeholder carries the example instead ("e.g. Ade Okafor or CUST-000123").
- **Listener re-indexes only when the name changed** (or the index is empty): the random padding would otherwise change the array on every flush and keep the entity dirty. `@PreUpdate` changes are written by Hibernate (proven by the IT's profile-update test), so the explicit-call fallback wasn't needed.
- **Startup also fills empty indexes** without a key change (customers created by an older pod during a rolling deploy, or inserted by JDBC).
- **Also fixed:** `%` and `_` were wildcards in all four global searches (loans, savings, groups, clients) — now literal through `common.persistence.LikePattern` with `ESCAPE '\'`; `CustomerMapper.toEntity` now ignores `keycloakId` explicitly (it was an unmapped-target warning; the create request never had it).
- **Also fixed:** the customers list showed every customer number as its first 8 characters — `row.externalId ?? row.id | slice:0:8` (an Angular pipe binds the whole `??`); now `row.externalId ?? (row.id | slice:0:8)`.
- **`nameIndex` and `indexedNames` are `@JsonIgnore`.** The full suite showed that `ConsentService.createConsent` writes the whole consent entity — and with it the customer, decrypted names included — into `audit_log`; `indexedNames` (then joined with `\u0000`) made the jsonb insert fail. The index fields can now never be serialised. The audit-PII problem itself predates this work and is wider (about 40 audit calls pass entities); it was raised with the user as its own piece of work.

