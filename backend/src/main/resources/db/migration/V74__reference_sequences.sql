-- V74 — Business references from sequences (2.1, cont. 104; com.cba.common.reference.ReferenceNumbers).
--
-- They were built from the clock in milliseconds, an in-memory counter or a few random characters, so
-- two writes in the same millisecond, a restart or enough volume gave a duplicate on the unique columns
-- (customers.external_id, loans.loan_account_number, payments.reference_number,
-- cash_transactions.reference_number, fraud_cases.case_number).
--
-- Each sequence starts after the highest number already used in its format, so no existing reference is
-- issued again: up to 12 digits counts (demo rows CUST-000001, 001-LN-0000001, PAY-000001; the old loan
-- numbers, millis % 10^7; CASE-001000+ from the old counter; an all-digit old EXT-/CASH- value). The old
-- millisecond numbers are 13 digits and can never equal a sequence number, so they are left out.

CREATE SEQUENCE IF NOT EXISTS customer_number_seq;
CREATE SEQUENCE IF NOT EXISTS loan_number_seq;
CREATE SEQUENCE IF NOT EXISTS payment_reference_seq;
CREATE SEQUENCE IF NOT EXISTS external_payment_reference_seq;
CREATE SEQUENCE IF NOT EXISTS transaction_reference_seq;
CREATE SEQUENCE IF NOT EXISTS hold_reference_seq;
CREATE SEQUENCE IF NOT EXISTS cash_reference_seq;
CREATE SEQUENCE IF NOT EXISTS fraud_case_number_seq;

-- setval(seq, n, true): the next value is n + 1. With nothing used yet: setval(seq, 1, false) → next is 1.
SELECT setval('customer_number_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(external_id FROM 6)::bigint), 0) AS m
    FROM customers WHERE external_id ~ '^CUST-[0-9]{1,12}$') t;

SELECT setval('loan_number_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(loan_account_number FROM 8)::bigint), 0) AS m
    FROM loans WHERE loan_account_number ~ '^001-LN-[0-9]{1,12}$') t;

SELECT setval('payment_reference_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(reference_number FROM 5)::bigint), 0) AS m
    FROM payments WHERE reference_number ~ '^PAY-[0-9]{1,12}$') t;

SELECT setval('external_payment_reference_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(reference_number FROM 5)::bigint), 0) AS m
    FROM payments WHERE reference_number ~ '^EXT-[0-9]{1,12}$') t;

SELECT setval('transaction_reference_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(reference_number FROM 5)::bigint), 0) AS m
    FROM transactions WHERE reference_number ~ '^TXN-[0-9]{1,12}$') t;

SELECT setval('hold_reference_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(reference_number FROM 5)::bigint), 0) AS m
    FROM account_holds WHERE reference_number ~ '^(HLD|CHD|CDB|CRV)-[0-9]{1,12}$') t;

SELECT setval('cash_reference_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(reference_number FROM 6)::bigint), 0) AS m
    FROM cash_transactions WHERE reference_number ~ '^CASH-[0-9]{1,12}$') t;

SELECT setval('fraud_case_number_seq', GREATEST(m, 1), m > 0) FROM (
    SELECT COALESCE(MAX(substring(case_number FROM 6)::bigint), 0) AS m
    FROM fraud_cases WHERE case_number ~ '^CASE-[0-9]{1,12}$') t;
