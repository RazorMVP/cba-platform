-- G.1 (plan docs/plans/2026-12-22-g1-group-collections-glim.md, G1a): a loan can be taken through a group.
--
-- Group lending here is the CBN's solidarity model (Guidelines for the Regulation and Supervision of Microfinance
-- Banks, 2020): each member borrows in their own name, the group shares responsibility. So a group loan is an
-- ordinary loan of the member, tagged with the group — its own schedule, accrual, IFRS 9 stage and CRMS line
-- (every borrower reported by BVN, CBN circular April 2021). "GLIM" is the group's list of those loans.
--
-- The old glim_accounts table modelled a single "parent group loan" with member shares. Nothing ever created a
-- row (no endpoint, and its NOT NULL share columns were never mapped), so it goes — but only when empty: a row
-- here was typed in by hand and this migration refuses to run rather than lose it. To go on, re-create each
-- share as the member's own loan through the group (POST /api/v1/loans with groupId), delete the rows, restart.

DO $$
DECLARE
    n bigint;
BEGIN
    IF to_regclass('public.glim_accounts') IS NOT NULL THEN
        EXECUTE 'SELECT count(*) FROM public.glim_accounts' INTO n;
        IF n > 0 THEN
            RAISE EXCEPTION 'V87: glim_accounts still has % row(s). GLIM is now the loans members take through their group (G.1) and the old table is dropped only when empty: re-create each share as the member''s own loan with groupId, delete the rows, then restart.',
                n;
        END IF;
    END IF;
END $$;

DROP TABLE IF EXISTS glim_accounts;

ALTER TABLE loans ADD COLUMN group_id UUID REFERENCES groups(id);
CREATE INDEX idx_loans_group ON loans(group_id) WHERE group_id IS NOT NULL;
