-- A term deposit's interest paid out monthly or quarterly instead of at maturity (plan
-- docs/plans/2026-12-21-deposit-open-items.md, P1a–P3a). Until now interest was paid only at maturity or pre-closure.
--
-- deposit_products.allowed_interest_payouts: what a deposit on this product may choose. AT_MATURITY is always
--   offered; MONTHLY and QUARTERLY only on FIXED_DEPOSIT products (a recurring deposit is still building up).
ALTER TABLE deposit_products
    ADD COLUMN allowed_interest_payouts VARCHAR(20)[] NOT NULL DEFAULT '{AT_MATURITY}';

-- deposit_account_terms:
--   interest_payout: the deposit's choice. A periodic payout falls on each 1- or 3-month anniversary of the start
--     date before maturity; what is left is paid at maturity as before.
--   interest_payout_account_id: where periodic payouts go — another active account of the same customer and currency.
--   interest_paid: gross interest already paid out (GL 2003 owes interest_accrued − interest_paid).
--   interest_tax_withheld: withholding tax taken from those payouts; on pre-closure the tax on interest that turns
--     out to be above the penal rate is given back (P3a).
--   interest_paid_through: the last payout date handled (paid, or kept accrued because it couldn't be paid).
ALTER TABLE deposit_account_terms
    ADD COLUMN interest_payout VARCHAR(20) NOT NULL DEFAULT 'AT_MATURITY'
        CHECK (interest_payout IN ('AT_MATURITY', 'MONTHLY', 'QUARTERLY')),
    ADD COLUMN interest_payout_account_id UUID REFERENCES accounts (id),
    ADD COLUMN interest_paid NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (interest_paid >= 0),
    ADD COLUMN interest_tax_withheld NUMERIC(19,4) NOT NULL DEFAULT 0 CHECK (interest_tax_withheld >= 0),
    ADD COLUMN interest_paid_through DATE,
    ADD CONSTRAINT chk_deposit_account_terms_payout_account
        CHECK (interest_payout = 'AT_MATURITY' OR interest_payout_account_id IS NOT NULL);

-- The demo USD fixed deposit product offers every choice, so the screens (P-2) can show them.
UPDATE deposit_products SET allowed_interest_payouts = '{AT_MATURITY,MONTHLY,QUARTERLY}'
WHERE id = '10000000-0000-0000-0000-000000000003' AND account_type = 'FIXED_DEPOSIT';
