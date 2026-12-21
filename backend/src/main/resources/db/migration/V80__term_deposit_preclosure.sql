-- GL posting PR 3c — term deposit pre-closure (plan docs/plans/2026-12-21-gl-pr3-term-deposits.md, D3a).
-- A term records when it ended and the rate its interest was paid at: the booked rate at maturity, the penal rate
-- (booked rate − the product's pre_closure_rate_reduction, floored at 0) when the customer closes it early.

ALTER TABLE deposit_account_terms
    ADD COLUMN closed_on DATE,
    ADD COLUMN paid_rate NUMERIC(8,4);

-- Terms that 3b already matured or renewed were paid at their booked rate on their maturity date.
UPDATE deposit_account_terms
SET closed_on = maturity_date, paid_rate = booked_rate
WHERE status IN ('MATURED', 'RENEWED');
