-- Deposit open items R — rate charts for term deposits
-- (plan docs/plans/2026-12-21-deposit-open-items.md, decisions R1a, R2a).
--
-- A FIXED_DEPOSIT or RECURRING_DEPOSIT product can have rate charts, each in force for a range of dates. A chart's
-- slabs give an annual rate for a band of terms and, optionally, a band of amounts. The rate booked when a deposit
-- opens (and when it renews) is the slab of the chart in force that day that matches its term and amount; with no
-- chart in force, the product's single interest_rate, as before. A booked rate never changes afterwards (IFRS 9
-- §4.2.1: the deposit's contractual rate is fixed at recognition), so a new chart reprices only new deposits.
--
-- Bands are "over X, up to and including Y" in both dimensions, so neighbouring bands share a boundary and leave no
-- gap: (0, 3], (3, 6], (6, 12] months covers every term from one day to a year, in any unit.

CREATE TABLE deposit_rate_charts (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    tenant_id       UUID,
    product_id      UUID          NOT NULL REFERENCES deposit_products (id),
    name            VARCHAR(100)  NOT NULL,
    -- The unit of every slab's term band (DAYS, WEEKS, MONTHS, YEARS).
    term_type       VARCHAR(10)   NOT NULL,
    effective_from  DATE          NOT NULL,
    effective_to    DATE,
    version         BIGINT        NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_by      VARCHAR(100),
    updated_by      VARCHAR(100),
    CONSTRAINT chk_rate_chart_dates CHECK (effective_to IS NULL OR effective_to >= effective_from)
);
CREATE INDEX idx_deposit_rate_charts_product ON deposit_rate_charts (product_id, effective_from);

CREATE TABLE deposit_rate_slabs (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    chart_id        UUID          NOT NULL REFERENCES deposit_rate_charts (id) ON DELETE CASCADE,
    position        INTEGER       NOT NULL,
    term_over       INTEGER       NOT NULL CHECK (term_over >= 0),
    term_up_to      INTEGER,
    amount_over     NUMERIC(19,4) CHECK (amount_over >= 0),
    amount_up_to    NUMERIC(19,4),
    annual_rate     NUMERIC(8,4)  NOT NULL CHECK (annual_rate >= 0 AND annual_rate <= 100),
    CONSTRAINT chk_rate_slab_term CHECK (term_up_to IS NULL OR term_up_to > term_over),
    CONSTRAINT chk_rate_slab_amount CHECK (amount_up_to IS NULL OR amount_up_to > COALESCE(amount_over, 0))
);
CREATE INDEX idx_deposit_rate_slabs_chart ON deposit_rate_slabs (chart_id, position);

-- The chart a deposit's rate was booked from (null: the product's rate). Also what stops a chart in use being deleted
-- or having its bands rewritten: the record of where a booked rate came from has to stay readable.
ALTER TABLE deposit_account_terms
    ADD COLUMN rate_chart_id UUID REFERENCES deposit_rate_charts (id);
CREATE INDEX idx_deposit_account_terms_rate_chart ON deposit_account_terms (rate_chart_id)
    WHERE rate_chart_id IS NOT NULL;
