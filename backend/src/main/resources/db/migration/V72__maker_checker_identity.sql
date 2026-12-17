-- V72 — maker-checker: the maker and checker are the signed-in users (Session 125 cont. 101,
-- decision M.1). Until now both were UUIDs the client sent (`madeByUserId` in the body,
-- `checkerUserId` as a parameter), so the two-person rule could be bypassed by naming someone
-- else, and nothing compared them. The service now records the AuditorAware identity (the same
-- one reports and external payments compare for 403 SAME_USER) in these text columns.
--
-- Existing rows keep what they had, marked as unverified: those ids were never checked.

ALTER TABLE maker_checkers
    ADD COLUMN IF NOT EXISTS made_by    VARCHAR(100),
    ADD COLUMN IF NOT EXISTS checked_by VARCHAR(100);

UPDATE maker_checkers
   SET made_by = 'unverified:' || COALESCE(made_by_user_id::text, 'unknown')
 WHERE made_by IS NULL;

UPDATE maker_checkers
   SET checked_by = 'unverified:' || checked_by_user_id::text
 WHERE checked_by IS NULL AND checked_by_user_id IS NOT NULL;

ALTER TABLE maker_checkers ALTER COLUMN made_by SET NOT NULL;

DROP INDEX IF EXISTS idx_maker_checkers_maker;
ALTER TABLE maker_checkers
    DROP COLUMN IF EXISTS made_by_user_id,
    DROP COLUMN IF EXISTS checked_by_user_id;

-- The list is filtered by status and shown newest first.
CREATE INDEX IF NOT EXISTS idx_maker_checkers_status_made_on ON maker_checkers(status, made_on_date DESC);
