-- T.2 — a till session belongs to its cashier (plan docs/plans/2026-12-21-t2-till-ownership.md, D1a–D4a).
-- Only the user linked to a session's cashier may put cash through it; the cashier or an ADMIN opens and
-- closes it. Who opened and who closed a session is recorded, so a shortage can be traced to a person.

ALTER TABLE teller_sessions
    ADD COLUMN opened_by VARCHAR(100),
    ADD COLUMN closed_by VARCHAR(100);

-- A staff record has at most one user (Fineract m_appuser.staff_id): a cashier is a staff record, and the
-- till check matches the signed-in user to it. If two users already share one, stop here and let a person
-- decide which one is the cashier — never pick one.
DO $$
BEGIN
    IF EXISTS (SELECT staff_id FROM platform_users WHERE staff_id IS NOT NULL
               GROUP BY staff_id HAVING count(*) > 1) THEN
        RAISE EXCEPTION 'T.2: several platform_users share one staff_id; unlink all but one before migrating';
    END IF;
END $$;

CREATE UNIQUE INDEX uq_platform_users_staff ON platform_users (staff_id) WHERE staff_id IS NOT NULL;

-- The demo users (V6) were named 'admin' and 'teller1', but Keycloak's demo realm signs them in as
-- admin@cba.com and teller@cba.com, so the username fallback (D3a) could never find them. Rename them only
-- while they are still the untouched demo rows.
UPDATE platform_users SET username = 'admin@cba.com'
WHERE id = '20000000-0000-0000-0000-000000000001' AND username = 'admin' AND keycloak_id = 'admin-keycloak-id'
  AND NOT EXISTS (SELECT 1 FROM platform_users WHERE username = 'admin@cba.com');

UPDATE platform_users SET username = 'teller@cba.com'
WHERE id = '20000000-0000-0000-0000-000000000002' AND username = 'teller1' AND keycloak_id = 'teller-keycloak-id'
  AND NOT EXISTS (SELECT 1 FROM platform_users WHERE username = 'teller@cba.com');
