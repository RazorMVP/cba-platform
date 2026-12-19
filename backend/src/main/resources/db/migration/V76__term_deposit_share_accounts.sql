-- V76 — Fixed deposit, recurring deposit and share accounts can be opened (A.1, 2026-12-19).
--
-- Until now no submission could be stored: account_number (NOT NULL) was never set, and V29 had added
-- a second column next to a V13 NOT NULL one, which the entity wrote instead, leaving the V13 column null:
--   fixed_deposit_accounts / recurring_deposit_accounts: nominal_annual_interest_rate (V29) beside
--     nominated_annual_interest_rate (V13, NOT NULL);
--   recurring_deposit_accounts: mandatory_recommended_deposit_amount (V29) beside
--     recurring_deposit_amount (V13, NOT NULL);
--   share_account_transactions: total_amount (V29) beside amount (V13, NOT NULL).
-- The entities now map the V13 columns; each V29 duplicate is merged into its V13 column and dropped.
-- No row can exist (every insert failed), but the merge keeps a value if one was written by hand.
-- No reporting view reads these tables.

-- ── account numbers (com.cba.common.reference.ReferenceNumbers): 001-FD-0000001, 001-RD-…, 001-SH-… ──
CREATE SEQUENCE IF NOT EXISTS fixed_deposit_number_seq;
CREATE SEQUENCE IF NOT EXISTS recurring_deposit_number_seq;
CREATE SEQUENCE IF NOT EXISTS share_account_number_seq;

-- ── fixed_deposit_accounts ────────────────────────────────────────────────────
UPDATE fixed_deposit_accounts
   SET nominated_annual_interest_rate = nominal_annual_interest_rate
 WHERE nominal_annual_interest_rate IS NOT NULL;
ALTER TABLE fixed_deposit_accounts DROP COLUMN IF EXISTS nominal_annual_interest_rate;

-- ── recurring_deposit_accounts ────────────────────────────────────────────────
UPDATE recurring_deposit_accounts
   SET nominated_annual_interest_rate = nominal_annual_interest_rate
 WHERE nominal_annual_interest_rate IS NOT NULL;
ALTER TABLE recurring_deposit_accounts DROP COLUMN IF EXISTS nominal_annual_interest_rate;

UPDATE recurring_deposit_accounts
   SET recurring_deposit_amount = mandatory_recommended_deposit_amount
 WHERE mandatory_recommended_deposit_amount IS NOT NULL;
ALTER TABLE recurring_deposit_accounts DROP COLUMN IF EXISTS mandatory_recommended_deposit_amount;

-- ── share_account_transactions ────────────────────────────────────────────────
UPDATE share_account_transactions
   SET amount = total_amount
 WHERE total_amount IS NOT NULL;
ALTER TABLE share_account_transactions DROP COLUMN IF EXISTS total_amount;
