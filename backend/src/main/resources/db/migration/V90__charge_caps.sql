-- L.4: loan-fee caps as dated rules the bank keeps up to date (CBN revises its Guide to Charges; the 2020 guide
-- "may be reviewed from time to time to reflect changes in the business environment"). A charge is checked against
-- the rule in force on its date; a rule in force or past keeps its numbers and can only be ended.

CREATE TABLE charge_caps (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       UUID,
    -- MANAGEMENT_FEE, FACILITY_ENHANCEMENT_FEE, RESTRUCTURING_FEE, COMMITMENT_FEE, TOTAL_LENDING_FEES, PENAL_CHARGE
    category        VARCHAR(30)   NOT NULL,
    -- LOCAL = the bank's functional currency, FOREIGN = any other, ANY = both
    currency_scope  VARCHAR(10)   NOT NULL,
    -- Per cent of the category's base; for PENAL_CHARGE per month of the unpaid amount.
    max_percent     NUMERIC(9,4)  NOT NULL,
    -- PENAL_CHARGE only: days after a due date before any penal charge.
    grace_days      INTEGER,
    effective_from  DATE          NOT NULL,
    effective_to    DATE,
    source          VARCHAR(200)  NOT NULL,
    version         BIGINT        NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by      VARCHAR(100),
    updated_by      VARCHAR(100),
    CONSTRAINT chk_charge_cap_category CHECK (category IN ('MANAGEMENT_FEE', 'FACILITY_ENHANCEMENT_FEE',
        'RESTRUCTURING_FEE', 'COMMITMENT_FEE', 'TOTAL_LENDING_FEES', 'PENAL_CHARGE')),
    CONSTRAINT chk_charge_cap_scope CHECK (currency_scope IN ('LOCAL', 'FOREIGN', 'ANY')),
    CONSTRAINT chk_charge_cap_percent CHECK (max_percent >= 0 AND max_percent <= 100),
    CONSTRAINT chk_charge_cap_grace CHECK (grace_days IS NULL OR (grace_days >= 0 AND grace_days <= 365)),
    CONSTRAINT chk_charge_cap_dates CHECK (effective_to IS NULL OR effective_to >= effective_from)
);
CREATE INDEX idx_charge_caps_category ON charge_caps (category, effective_from);

-- What kind of regulated fee a loan charge is. Null: a penalty is PENAL_CHARGE, a DISBURSEMENT charge
-- MANAGEMENT_FEE, any other is checked only against the total.
ALTER TABLE charge_definitions ADD COLUMN regulatory_category VARCHAR(30);
ALTER TABLE charge_definitions ADD CONSTRAINT chk_charge_definition_category CHECK (regulatory_category IS NULL
    OR regulatory_category IN ('MANAGEMENT_FEE', 'FACILITY_ENHANCEMENT_FEE', 'RESTRUCTURING_FEE', 'COMMITMENT_FEE',
        'PENAL_CHARGE'));

-- CBN Guide to Charges by Banks, Other Financial and Non-Bank Financial Institutions, effective 1 January 2020.
-- Grace days 7 (banks; footnote 4). A microfinance bank sets 3 (Part 2A, footnote 3).
INSERT INTO charge_caps (category, currency_scope, max_percent, grace_days, effective_from, source) VALUES
    ('MANAGEMENT_FEE',           'ANY',     1.0000, NULL, DATE '2020-01-01', 'CBN Guide to Charges 2020, §2.2.1: maximum of 1% of the principal amount disbursed'),
    ('FACILITY_ENHANCEMENT_FEE', 'ANY',     1.0000, NULL, DATE '2020-01-01', 'CBN Guide to Charges 2020, §2.2.2: maximum of 1% of the additional amount disbursed'),
    ('RESTRUCTURING_FEE',        'ANY',     0.5000, NULL, DATE '2020-01-01', 'CBN Guide to Charges 2020, §2.2.3: maximum of 0.5% of the outstanding amount being restructured'),
    ('COMMITMENT_FEE',           'ANY',     1.0000, NULL, DATE '2020-01-01', 'CBN Guide to Charges 2020, §2.2.4: maximum of 1% on the undisbursed amount'),
    ('TOTAL_LENDING_FEES',       'ANY',     2.0000, NULL, DATE '2020-01-01', 'CBN Guide to Charges 2020, §2.2: total lending fees shall not exceed 2 per cent'),
    ('PENAL_CHARGE',             'LOCAL',   1.0000, 7,    DATE '2020-01-01', 'CBN Guide to Charges 2020, §2.1.9: naira, maximum of 1% flat per month of unpaid amount'),
    ('PENAL_CHARGE',             'FOREIGN', 0.2500, 7,    DATE '2020-01-01', 'CBN Guide to Charges 2020, §2.1.9: foreign currency, maximum of 0.25% flat per month of unpaid amount');

-- The demo loan products' flat origination fees broke the management-fee cap they now face (USD Personal Loan:
-- 50.00 on a minimum principal of 500 = 10 %). Brought to 1 % of each product's minimum principal, so they fit at any
-- principal the product allows. Only the six demo products; a bank's own products are left as they are (runbook §9).
UPDATE loan_products
SET origination_fee = ROUND(min_principal * 0.01, 2)
WHERE id IN ('20000000-0000-0000-0000-000000000001', '20000000-0000-0000-0000-000000000002',
             '20000000-0000-0000-0000-000000000003', '20000000-0000-0000-0000-000000000004',
             '20000000-0000-0000-0000-000000000005', '20000000-0000-0000-0000-000000000006')
  AND origination_fee > ROUND(min_principal * 0.01, 2);
