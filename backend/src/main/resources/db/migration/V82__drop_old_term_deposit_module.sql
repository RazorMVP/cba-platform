-- GL posting PR 3f (plan docs/plans/2026-12-21-gl-pr3-term-deposits.md): the separate fixed / recurring deposit
-- module goes. Term deposits run on the deposit-account engine — `accounts` FIXED_DEPOSIT (3a) and
-- RECURRING_DEPOSIT (3e) with `deposit_account_terms` — and the old module has taken no new applications since
-- A.2 (410). No money ever moved through it: its activate / mature / prematureClose answered 501 (A.1, D1a).
--
-- Its tables are dropped only when empty. A row here is an application or a product someone entered by hand
-- (none were seeded): this migration refuses to run rather than lose it. To go on, re-create a product as a deposit
-- product (FIXED_DEPOSIT or RECURRING_DEPOSIT, with its term range), open the customer's deposit with
-- POST /api/v1/accounts, then delete the old rows and restart.

DO $$
DECLARE
    t text;
    n bigint;
BEGIN
    FOREACH t IN ARRAY ARRAY['deposit_account_transactions', 'fixed_deposit_accounts', 'recurring_deposit_accounts',
                             'fixed_deposit_products', 'recurring_deposit_products']
    LOOP
        IF to_regclass('public.' || t) IS NOT NULL THEN
            EXECUTE format('SELECT count(*) FROM public.%I', t) INTO n;
            IF n > 0 THEN
                RAISE EXCEPTION 'V82: % still has % row(s). The old fixed / recurring deposit module is removed in GL posting PR 3f and its tables are dropped only when empty: move these to deposit products / accounts (POST /api/v1/accounts), delete them, then restart.',
                    t, n;
            END IF;
        END IF;
    END LOOP;
END $$;

DROP TABLE IF EXISTS deposit_account_transactions;
DROP TABLE IF EXISTS fixed_deposit_accounts;
DROP TABLE IF EXISTS recurring_deposit_accounts;
DROP TABLE IF EXISTS fixed_deposit_products;
DROP TABLE IF EXISTS recurring_deposit_products;

DROP SEQUENCE IF EXISTS fixed_deposit_number_seq;
DROP SEQUENCE IF EXISTS recurring_deposit_number_seq;
