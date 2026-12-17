-- V25 — card-service numbers from sequences (2.1, cont. 104; com.cba.card.common.CardSequences).
--
-- bureau_batch_seq   bureau_jobs.batch_ref (UNIQUE) "CBA-<date>-NNNNNN" — was an in-memory counter that
--                    restarted at 1, so a restart repeated the day's first batch reference.
-- terminal_stan_seq  the terminal simulator's STAN (DE11): six digits, wrapping as ISO 8583 STANs do.
--
-- Card numbers and DPANs get no sequence on purpose: sequential card numbers can be enumerated. They are
-- random (SecureRandom), Luhn-valid, and redrawn when their pan_hash / dpan_hash exists (CardService,
-- TokenService).

CREATE SEQUENCE IF NOT EXISTS bureau_batch_seq;
CREATE SEQUENCE IF NOT EXISTS terminal_stan_seq MINVALUE 1 MAXVALUE 999999 CYCLE;

-- After the highest batch number already used (setval(seq, n, true): next is n + 1).
-- "CBA-" + 8 date digits + "-" is 13 characters, so the number starts at character 14.
SELECT setval('bureau_batch_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(batch_ref FROM 14)::bigint), 0) AS m
    FROM bureau_jobs WHERE batch_ref ~ '^CBA-[0-9]{8}-[0-9]{1,12}$') t;
