-- Deposit open items N (plan docs/plans/2026-12-21-deposit-open-items.md, N1a–N2a): reminders before a
-- recurring-deposit instalment falls due, and one the day after an instalment is missed, by email and SMS.

-- ── How many days before an instalment falls due its reminder goes out (RECURRING_DEPOSIT products) ──────────
-- Null = no reminders. 1–30 days.
ALTER TABLE deposit_products
    ADD COLUMN instalment_reminder_days INTEGER
        CONSTRAINT chk_deposit_products_reminder_days CHECK (instalment_reminder_days BETWEEN 1 AND 30);

-- The demo recurring deposit product reminds 3 days ahead.
UPDATE deposit_products SET instalment_reminder_days = 3
WHERE id = '10000000-0000-0000-0000-000000000009' AND account_type = 'RECURRING_DEPOSIT';

-- ── A reminder is sent once ──────────────────────────────────────────────────────────────────────────────────
-- dedup_key = account + due date + kind + channel, set on SENT and SKIPPED rows only, so a failed send is tried
-- again on the next run while the instalment is still in its window, and a rerun sends nothing twice.
ALTER TABLE notification_logs
    ADD COLUMN dedup_key  VARCHAR(200),
    ADD COLUMN account_id UUID;

CREATE UNIQUE INDEX uq_notification_logs_dedup_key ON notification_logs (dedup_key) WHERE dedup_key IS NOT NULL;
CREATE INDEX idx_notification_logs_account ON notification_logs (account_id) WHERE account_id IS NOT NULL;

-- ── The four templates (service messages about the customer's own product: NDPA 2023 s.25(1)(b)) ───────────
INSERT INTO notification_templates (name, event_type, delivery_method, subject, body)
SELECT v.name, v.event_type, v.delivery_method, v.subject, v.body
FROM (VALUES
  ('Recurring Deposit Instalment Due — Email', 'RD_INSTALMENT_DUE', 'EMAIL',
   'Your recurring deposit instalment is due on {{dueDate}}',
   'Dear {{customerName}}, instalment {{instalmentNumber}} of {{amount}} {{currency}} on your recurring deposit '
   || '{{accountNumber}} falls due on {{dueDate}}. You can pay it from your account, by transfer or at a branch.'),
  ('Recurring Deposit Instalment Due — SMS', 'RD_INSTALMENT_DUE', 'SMS', NULL,
   'CBA: Instalment {{instalmentNumber}} of {{amount}} {{currency}} on deposit {{accountNumber}} is due on {{dueDate}}.'),
  ('Recurring Deposit Instalment Missed — Email', 'RD_INSTALMENT_MISSED', 'EMAIL',
   'A recurring deposit instalment has not been paid',
   'Dear {{customerName}}, instalment {{instalmentNumber}} of {{amount}} {{currency}} on your recurring deposit '
   || '{{accountNumber}} was due on {{dueDate}} and has not been paid. You can still pay it from your account, '
   || 'by transfer or at a branch; interest is earned on each payment from the day it arrives.'),
  ('Recurring Deposit Instalment Missed — SMS', 'RD_INSTALMENT_MISSED', 'SMS', NULL,
   'CBA: Instalment {{instalmentNumber}} of {{amount}} {{currency}} on deposit {{accountNumber}}, due {{dueDate}}, '
   || 'is unpaid. You can still pay it.')
) AS v(name, event_type, delivery_method, subject, body)
WHERE NOT EXISTS (SELECT 1 FROM notification_templates t WHERE t.name = v.name);
