-- ─────────────────────────────────────────────────────────────────────────────
-- V71 — Customer name search through a blind index (plan 2026-12-16-customer-name-blind-index)
-- ─────────────────────────────────────────────────────────────────────────────
-- Names are encrypted with a random salt and IV, so SQL can't compare them. name_index holds keyed
-- hashes (HMAC-SHA256, 16 bytes, base64url) of each normalised name word and of its 3- to 12-letter
-- prefixes, padded with random values to 64 entries in random order (com.cba.customer.CustomerNameIndex).
-- The key (CUSTOMER_NAME_INDEX_KEY) never reaches the database. A search hashes the typed words the
-- same way and asks for rows whose array contains them all (@>), which the GIN index answers.
--
-- Not exposed to reports: reporting.customers (V66) lists its columns explicitly.
--
-- Existing rows start empty and are filled at startup by CustomerNameIndexRebuilder, which also
-- rebuilds every row when the key changes. customer_name_index_state records the key check value the
-- index was built with (one row) — kept out of global_configurations, which admins edit on screen.

-- VARCHAR[], not TEXT[]: Hibernate binds a Java String[] as varchar[], and PostgreSQL has no @> between the two.
ALTER TABLE customers ADD COLUMN IF NOT EXISTS name_index VARCHAR[] NOT NULL DEFAULT '{}';

CREATE INDEX IF NOT EXISTS idx_customers_name_index ON customers USING GIN (name_index);

CREATE TABLE IF NOT EXISTS customer_name_index_state (
    id          SMALLINT     PRIMARY KEY CHECK (id = 1),
    key_check   VARCHAR(32)  NOT NULL,
    customers   INTEGER      NOT NULL,
    rebuilt_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
