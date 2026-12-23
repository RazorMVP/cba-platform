-- L.3: optimistic-lock version on repayment schedule rows, a backstop to the loan row lock.
-- Every path that moves money on a loan or writes its schedule locks the loan row first (SELECT … FOR UPDATE);
-- a writer that forgets the lock now fails on this version instead of silently overwriting another's change
-- (two interest-only repayments at once used to be both debited while the schedule kept one).
ALTER TABLE loan_repayment_schedule ADD COLUMN IF NOT EXISTS version BIGINT NOT NULL DEFAULT 0;
