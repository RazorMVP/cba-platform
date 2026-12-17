-- V26 — Card reversals find their original by DE90, not by card + STAN alone (2.1 PR B, decision D3a).
--
-- A STAN (DE11) is six digits, kept per terminal and wrapping, so card + STAN named the wrong original once a
-- second terminal or a later day reused the number: the reversal was refused as "already reversed", or gave
-- back money from another transaction. DE90 names the original by MTI, STAN and its DE7 transmission date and
-- time, so authorizations now keep their DE7, and a 0400 keeps the authorization it reversed.

ALTER TABLE authorization_log ADD COLUMN IF NOT EXISTS transmission_datetime VARCHAR(10);
ALTER TABLE authorization_log ADD COLUMN IF NOT EXISTS reversal_of UUID REFERENCES authorization_log(id);

-- The original's lookup (card, STAN; newest first) and the reversal guard (card, STAN, MTI).
CREATE INDEX IF NOT EXISTS idx_auth_log_card_stan ON authorization_log (card_id, stan, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_auth_log_reversal_of ON authorization_log (reversal_of) WHERE reversal_of IS NOT NULL;
