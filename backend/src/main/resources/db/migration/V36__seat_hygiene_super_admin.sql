-- Super admin continuity: whether each account is a super admin (the Directory's isAdmin flag alone,
-- as the scan read it) and, for a super admin only, when it last signed in. Nobody else's sign-in is
-- kept here. Expand-only (README, "Database migrations and rolling deploys"): two new nullable columns.
--
-- Null means unknown: rows written before these columns, a flag Google did not send, and a sign-in
-- Google has no date for. Unknown never makes a claim (SOLE_SUPER_ADMIN, SUPER_ADMIN_NOT_SIGNING_IN).
alter table seat_hygiene add column super_admin boolean;
alter table seat_hygiene add column last_sign_in_at timestamptz;
