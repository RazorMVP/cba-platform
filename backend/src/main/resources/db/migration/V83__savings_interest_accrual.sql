-- Savings interest accrues nightly and is credited at the end of each posting period (plan
-- docs/plans/2026-12-21-deposit-open-items.md, W1a). Until now the nightly job credited each day's interest straight
-- to the balance, gross: no withholding tax could be taken (10 % of a day's interest rounds to nothing) and the
-- product's interest_posting_period_type was read by nothing.
--
-- interest_accrued: earned and owed (GL 2003 Interest Payable), not yet credited; after a credit only the part below
--   the currency's minor unit stays, to be credited with the next period.
-- interest_accrued_through: the last night accrued. NULL (every account on deploy day, W4a) = accrue one night, the
--   night of the business date, which is what the old job did — nothing is accrued twice or back-calculated.
ALTER TABLE accounts ADD COLUMN interest_accrued NUMERIC(19,4) NOT NULL DEFAULT 0;
ALTER TABLE accounts ADD COLUMN interest_accrued_through DATE;

-- One withholding tax setting for all deposit interest (W2a).
UPDATE global_configurations
SET description = 'Withholding tax taken from deposit interest (savings and term deposits) when it is credited, in whole percent. Disabled = none.'
WHERE name = 'withholding-tax-on-deposit-interest';
