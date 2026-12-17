-- V73 — decision reasons out of the audit log (Session 125 cont. 102, decision R.1;
-- plan docs/plans/2026-12-17-decision-reasons.md).
--
-- The reason a staff member types for a decision (loan reject / write-off / waiver / foreclosure,
-- external payment outcome, partner suspension, consent revoke, account hold) can name or describe
-- a person. audit_log is append-only and kept ten years, so a reason written there could never be
-- erased (NDPA 2023 s.24(1)(c), s.34). Reasons now live here; the audit entry records `reasonId`.
-- A reason can be redacted (text removed, who / when / why kept); the row itself stays.

CREATE TABLE decision_reasons (
    id                  UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    entity_type         VARCHAR(50)  NOT NULL,
    entity_id           VARCHAR(100) NOT NULL,
    action              VARCHAR(50)  NOT NULL,
    reason              TEXT,
    given_by            VARCHAR(100) NOT NULL,
    given_at            TIMESTAMPTZ  NOT NULL DEFAULT now(),
    redacted_at         TIMESTAMPTZ,
    redacted_by         VARCHAR(100),
    redaction_basis     VARCHAR(30),
    redaction_reference VARCHAR(64),
    version             BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT decision_reasons_text_or_redacted
        CHECK ((reason IS NOT NULL AND redacted_at IS NULL) OR (reason IS NULL AND redacted_at IS NOT NULL))
);

CREATE INDEX idx_decision_reasons_entity ON decision_reasons (entity_type, entity_id);
