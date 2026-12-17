-- V25 — card-service numbers from sequences (2.1, cont. 104; com.cba.card.common.CardSequences).
--
-- bureau_batch_seq   bureau_jobs.batch_ref (UNIQUE) "CBA-<date>-NNNNNN" — was an in-memory counter that
--                    restarted at 1, so a restart repeated the day's first batch reference.
-- card_number_seq    the account part of a BaaS-issued card number (BIN + account + Luhn check digit) —
--                    was random digits with no check digit, colliding on UNIQUE pan_hash.
-- token_number_seq   the account part of a DPAN (token BIN + account + check digit + the card's last 4).
-- terminal_stan_seq  the terminal simulator's STAN (DE11): six digits, wrapping as ISO 8583 STANs do.
--
-- Card numbers already issued are encrypted, so these can't start past them; issuing skips a number
-- whose pan_hash / dpan_hash already exists (CardService, TokenService).

CREATE SEQUENCE IF NOT EXISTS bureau_batch_seq;
CREATE SEQUENCE IF NOT EXISTS card_number_seq;
CREATE SEQUENCE IF NOT EXISTS token_number_seq;
CREATE SEQUENCE IF NOT EXISTS terminal_stan_seq MINVALUE 1 MAXVALUE 999999 CYCLE;

-- After the highest batch number already used (setval(seq, n, true): next is n + 1).
-- "CBA-" + 8 date digits + "-" is 13 characters, so the number starts at character 14.
SELECT setval('bureau_batch_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(batch_ref FROM 14)::bigint), 0) AS m
    FROM bureau_jobs WHERE batch_ref ~ '^CBA-[0-9]{8}-[0-9]{1,12}$') t;
