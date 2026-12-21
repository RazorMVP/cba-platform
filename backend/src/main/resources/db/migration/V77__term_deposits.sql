-- GL posting PR 3a — term deposits on the deposit-account engine (plan docs/plans/2026-12-21-gl-pr3-term-deposits.md,
-- decision D3a of A.2: the bank's term deposit is an accounts row of type FIXED_DEPOSIT, with its term beside it —
-- Apache Fineract's FixedDepositAccount extends SavingsAccount, term in m_deposit_account_term_and_preclosure).
--
-- A term deposit is a financial liability at amortised cost (IFRS 9 §4.2.1): its interest is an expense of every
-- day it is held and is owed until maturity, so it accrues daily to Interest Payable (2003), not to the customer's
-- balance. CBN returns report time deposits apart from savings and demand deposits, so termed accounts post to
-- their own control account (2002). Withholding tax on interest (2600) is deducted when interest is paid (3b, 3c).

-- ── The product's term rules (FIXED_DEPOSIT products) ────────────────────────────────────────────────────────────
ALTER TABLE deposit_products
    ADD COLUMN min_deposit_term           INTEGER,
    ADD COLUMN min_deposit_term_type      VARCHAR(10),
    ADD COLUMN max_deposit_term           INTEGER,
    ADD COLUMN max_deposit_term_type      VARCHAR(10),
    ADD COLUMN min_deposit_amount         NUMERIC(19,4),
    ADD COLUMN max_deposit_amount         NUMERIC(19,4),
    -- Percentage points taken off the booked rate when the deposit is closed early (D3a; floored at 0).
    ADD COLUMN pre_closure_rate_reduction NUMERIC(8,4);

-- ── Which accounts are term deposits ─────────────────────────────────────────────────────────────────────────────
-- Set when the account is opened with a term. FIXED_DEPOSIT accounts opened before 3a keep FALSE: they keep
-- working as savings accounts and keep posting to 2001, so their GL and customer balances stay reconciled.
ALTER TABLE accounts ADD COLUMN term_deposit BOOLEAN NOT NULL DEFAULT FALSE;

-- ── The term ─────────────────────────────────────────────────────────────────────────────────────────────────────
CREATE TABLE deposit_account_terms (
    id                          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id                   UUID,
    account_id                  UUID          NOT NULL REFERENCES accounts (id),
    principal                   NUMERIC(19,4) NOT NULL CHECK (principal > 0),
    -- The rate fixed when the deposit opened: a later product rate change never reprices it.
    booked_rate                 NUMERIC(8,4)  NOT NULL CHECK (booked_rate >= 0),
    deposit_period              INTEGER       NOT NULL CHECK (deposit_period > 0),
    deposit_period_type         VARCHAR(10)   NOT NULL,
    start_date                  DATE,
    maturity_date               DATE,
    maturity_instruction        VARCHAR(30)   NOT NULL,
    maturity_target_account_id  UUID REFERENCES accounts (id),
    interest_accrued            NUMERIC(19,4) NOT NULL DEFAULT 0,
    interest_accrued_through    DATE,
    status                      VARCHAR(20)   NOT NULL,
    renewal_count               INTEGER       NOT NULL DEFAULT 0,
    version                     BIGINT        NOT NULL DEFAULT 0,
    created_at                  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at                  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by                  VARCHAR(100),
    updated_by                  VARCHAR(100),
    CONSTRAINT chk_deposit_term_status
        CHECK (status IN ('PENDING', 'ACTIVE', 'MATURED', 'PRE_CLOSED', 'RENEWED')),
    CONSTRAINT chk_deposit_term_instruction
        CHECK (maturity_instruction IN ('HOLD', 'TRANSFER_TO_SAVINGS', 'RENEW_PRINCIPAL', 'RENEW_PRINCIPAL_AND_INTEREST')),
    CONSTRAINT chk_deposit_term_dates
        CHECK (status = 'PENDING' OR (start_date IS NOT NULL AND maturity_date > start_date))
);
CREATE INDEX idx_deposit_account_terms_account ON deposit_account_terms (account_id);
CREATE INDEX idx_deposit_account_terms_status_maturity ON deposit_account_terms (status, maturity_date);
-- One live term per account: a renewal closes the old row (RENEWED) before it opens the next.
CREATE UNIQUE INDEX uq_deposit_account_terms_live ON deposit_account_terms (account_id)
    WHERE status IN ('PENDING', 'ACTIVE');

-- ── GL ───────────────────────────────────────────────────────────────────────────────────────────────────────────
INSERT INTO gl_accounts (id, name, gl_code, account_type, usage, parent_id, description, manual_entries_allowed)
SELECT v.id::uuid, v.name, v.gl_code, v.account_type, 'DETAIL', v.parent_id::uuid, v.description, v.manual
FROM (VALUES
    ('30000000-0000-0000-0000-000000000048', 'Time Deposits', '2002', 'LIABILITY',
     '30000000-0000-0000-0000-000000000010',
     'Customer term (fixed) deposits, apart from savings and demand deposits for CBN returns; amortised cost (IFRS 9 §4.2.1).',
     FALSE),
    ('30000000-0000-0000-0000-000000000049', 'Interest Payable on Deposits', '2003', 'LIABILITY',
     '30000000-0000-0000-0000-000000000010',
     'Interest on term deposits accrued daily and owed until it is paid at maturity or pre-closure (IFRS 9 §4.2.1, Appendix A).',
     FALSE),
    ('30000000-0000-0000-0000-00000000004a', 'Withholding Tax Payable', '2600', 'LIABILITY',
     '30000000-0000-0000-0000-000000000010',
     'Withholding tax deducted from deposit interest, owed to the tax authority until remitted by manual journal '
     || '(Deduction of Tax at Source (Withholding) Regulations 2024; Nigeria Tax Administration Act 2025 s.51).',
     TRUE)
) AS v(id, name, gl_code, account_type, parent_id, description, manual)
WHERE NOT EXISTS (SELECT 1 FROM gl_accounts g WHERE g.gl_code = v.gl_code);

INSERT INTO financial_activity_accounts (financial_activity, gl_account_id)
SELECT m.activity, g.id
FROM (VALUES ('LIABILITY_TIME_DEPOSITS',     '2002'),
             ('LIABILITY_INTEREST_PAYABLE',  '2003'),
             ('LIABILITY_WITHHOLDING_TAX',   '2600')) AS m(activity, gl_code)
JOIN gl_accounts g ON g.gl_code = m.gl_code
ON CONFLICT (financial_activity) DO NOTHING;

-- ── Demo fixed-deposit products get their terms ─────────────────────────────────────────────────────────────────
-- Their minimum balance was the only "minimum deposit" they had; as a floor it would stop a matured deposit ever
-- being paid out in full, so it becomes the minimum deposit amount.
UPDATE deposit_products
SET min_deposit_term = 12, min_deposit_term_type = 'MONTHS', max_deposit_term = 12, max_deposit_term_type = 'MONTHS',
    min_deposit_amount = minimum_balance, minimum_balance = 0, pre_closure_rate_reduction = 2.0
WHERE id = '10000000-0000-0000-0000-000000000003';

UPDATE deposit_products
SET min_deposit_term = 3, min_deposit_term_type = 'MONTHS', max_deposit_term = 24, max_deposit_term_type = 'MONTHS',
    min_deposit_amount = minimum_balance, minimum_balance = 0, pre_closure_rate_reduction = 2.5
WHERE id = '10000000-0000-0000-0000-000000000006';
