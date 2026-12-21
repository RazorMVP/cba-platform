-- GL posting PR 3b — term deposits at maturity (plan docs/plans/2026-12-21-gl-pr3-term-deposits.md, D1a, D2a, D4a).
-- On its maturity date a term deposit's accrued interest is paid (DR 2003 / CR the deposit), withholding tax is
-- taken from it (DR the deposit / CR 2600), and its maturity instruction is applied.

-- Withholding tax on deposit interest, in whole percent (D4a): 10 under the Deduction of Tax at Source (Withholding)
-- Regulations 2024 and, from 1 January 2026, the Nigeria Tax Act 2025 / Nigeria Tax Administration Act 2025 s.51 —
-- foreign-currency deposit interest included. Deducted when interest is paid, not as it accrues. A change of law
-- is a change of this value; switched off (is_enabled false), nothing is withheld.
INSERT INTO global_configurations (name, numeric_value, is_enabled, description)
VALUES ('withholding-tax-on-deposit-interest', 10, TRUE,
        'Withholding tax taken from term deposit interest when it is paid, in whole percent. Disabled = none.')
ON CONFLICT (name) DO NOTHING;

-- A customer exempt from withholding tax on deposit interest (D4a), set by an ADMIN with evidence on file.
ALTER TABLE customers ADD COLUMN withholding_tax_exempt BOOLEAN NOT NULL DEFAULT FALSE;
