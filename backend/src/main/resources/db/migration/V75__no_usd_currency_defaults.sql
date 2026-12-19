-- ═══════════════════════════════════════════════════════════════════
-- V75 — no silent USD (C.1)
--
-- Every currency_code column was created with DEFAULT 'USD'. Code that forgot to set a
-- currency therefore stored USD without an error, whatever the bank's currency. From C.1 the
-- application chooses every currency itself (the request's ISO 4217 code, the record's own,
-- the product's, or the bank's functional currency — IAS 21 §8); a forgotten one must fail
-- NOT NULL instead of becoming USD.
--
-- 1. Fixed deposit, recurring deposit and share ACCOUNTS never mapped currency_code, so the
--    default wrote USD into every one of them. Nothing reads the column yet; it now takes the
--    product's currency at submission, and existing rows are corrected from their product.
-- 2. The 25 defaults are dropped. NOT NULL stays.
-- ═══════════════════════════════════════════════════════════════════

UPDATE fixed_deposit_accounts a SET currency_code = p.currency_code
  FROM fixed_deposit_products p WHERE a.product_id = p.id AND a.currency_code IS DISTINCT FROM p.currency_code;

UPDATE recurring_deposit_accounts a SET currency_code = p.currency_code
  FROM recurring_deposit_products p WHERE a.product_id = p.id AND a.currency_code IS DISTINCT FROM p.currency_code;

UPDATE share_accounts a SET currency_code = p.currency_code
  FROM share_products p WHERE a.product_id = p.id AND a.currency_code IS DISTINCT FROM p.currency_code;

ALTER TABLE loan_products                ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE deposit_products             ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE accounts                     ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE transactions                 ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE payments                     ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE standing_orders              ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE teller_sessions              ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE cash_transactions            ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE journal_entries              ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE charge_definitions           ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE loan_charges                 ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE client_charges               ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE fixed_deposit_products       ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE fixed_deposit_accounts       ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE recurring_deposit_products   ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE recurring_deposit_accounts   ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE deposit_account_transactions ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE share_products               ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE share_accounts               ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE gsim_accounts                ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE collaterals                  ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE provisioning_entry_details   ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE treasury_placements          ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE treasury_interbank_positions ALTER COLUMN currency_code DROP DEFAULT;
ALTER TABLE tenants                      ALTER COLUMN currency_code DROP DEFAULT;
