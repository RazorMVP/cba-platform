-- G.1 G1b: a collection sheet can be saved. Each line becomes a loan repayment on the meeting date, all lines
-- in one transaction (decisions G3a–G6a, docs/plans/2026-12-22-g1-group-collections-glim.md).

-- Who saved the sheet (the signed-in user, as the audit log records it) and the till its cash went into.
ALTER TABLE collection_sheets
    ADD COLUMN processed_by      VARCHAR(100),
    ADD COLUMN teller_session_id UUID REFERENCES teller_sessions(id);

-- What each line collected and from where: CASH (the sheet's till) or ACCOUNT (the borrower's own account),
-- and the journal transaction of the repayment it made. A line saved with 0 has neither.
ALTER TABLE collection_sheet_items
    ADD COLUMN payment_method      VARCHAR(10) CHECK (payment_method IN ('CASH', 'ACCOUNT')),
    ADD COLUMN source_account_id   UUID REFERENCES accounts(id),
    ADD COLUMN journal_transaction_id VARCHAR(100);
