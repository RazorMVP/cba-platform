-- GL posting PR 3e — recurring deposits on the deposit-account engine
-- (plan docs/plans/2026-12-21-gl-pr3e-recurring-deposits.md, decisions R1a–R6a; PR 3 plan D6a).
--
-- A recurring deposit is a term deposit paid in by instalments: an accounts row of type RECURRING_DEPOSIT with its
-- term in deposit_account_terms, as a fixed deposit (3a). Interest is earned on each payment from the day it arrived
-- (IFRS 9 §4.2.1, Appendix A: an expense of every day the money is held), so each payment is kept as a contribution.
-- Missed instalments are derived from the schedule and the total paid in, never stored (R3a).

-- ── The product's instalment frequency (RECURRING_DEPOSIT products) ─────────────────────────────────────────────
-- min/max_deposit_amount (V77) are the instalment range for these products.
ALTER TABLE deposit_products
    ADD COLUMN recurring_frequency      INTEGER CHECK (recurring_frequency > 0),
    ADD COLUMN recurring_frequency_type VARCHAR(10);

-- ── The account's instalment, fixed when it opens ───────────────────────────────────────────────────────────────
-- The frequency is copied from the product so a later product change never reshapes a running schedule.
-- For a recurring deposit, principal is what has been paid in (the first instalment before activation).
ALTER TABLE deposit_account_terms
    ADD COLUMN instalment_amount        NUMERIC(19,4) CHECK (instalment_amount > 0),
    ADD COLUMN recurring_frequency      INTEGER CHECK (recurring_frequency > 0),
    ADD COLUMN recurring_frequency_type VARCHAR(10),
    ADD CONSTRAINT chk_deposit_term_instalment
        CHECK ((instalment_amount IS NULL) = (recurring_frequency IS NULL)
           AND (recurring_frequency IS NULL) = (recurring_frequency_type IS NULL));

-- ── Each payment into a recurring deposit, dated ────────────────────────────────────────────────────────────────
CREATE TABLE term_deposit_contributions (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       UUID,
    term_id         UUID          NOT NULL REFERENCES deposit_account_terms (id),
    paid_on         DATE          NOT NULL,
    amount          NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    transaction_id  UUID REFERENCES transactions (id),
    version         BIGINT        NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now()
);
CREATE INDEX idx_term_deposit_contributions_term ON term_deposit_contributions (term_id, paid_on);

-- ── Account numbers 001-RCD-nnnnnnn ─────────────────────────────────────────────────────────────────────────────
INSERT INTO account_number_sequences (branch_code, account_type)
VALUES ('001', 'RCD')
ON CONFLICT (branch_code, account_type) DO NOTHING;

-- ── A demo product: USD 50–10,000 a month for 6–24 months at 6 % ───────────────────────────────────────────────
-- Its money sits in Time Deposits (2002) through the LIABILITY_TIME_DEPOSITS mapping, as term deposits do (3a).
INSERT INTO deposit_products (id, name, short_name, description, account_type, currency_code, minimum_balance,
                              interest_rate, interest_compounding, min_deposit_term, min_deposit_term_type,
                              max_deposit_term, max_deposit_term_type, min_deposit_amount, max_deposit_amount,
                              pre_closure_rate_reduction, recurring_frequency, recurring_frequency_type)
SELECT '10000000-0000-0000-0000-000000000009', 'Monthly Savings Plan', 'RDMP',
       'Recurring deposit: a fixed amount every month, paid out with interest at maturity',
       'RECURRING_DEPOSIT', 'USD', 0, 6.00, 'MONTHLY', 6, 'MONTHS', 24, 'MONTHS', 50, 10000, 2.0, 1, 'MONTHS'
WHERE NOT EXISTS (SELECT 1 FROM deposit_products WHERE id = '10000000-0000-0000-0000-000000000009'
                                                     OR short_name = 'RDMP');
