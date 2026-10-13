-- Whether each person holds an admin role, as the scan knew it: the Directory's isAdmin /
-- isDelegatedAdmin when Google gave them, else the usage report's admin role count (live scan,
-- 2026-10-13: the report left the count out and the domain's super admin showed as "no admin known").
-- Expand-only (README, "Database migrations and rolling deploys"): one new nullable column.
--
-- Null for rows written before this column, and when neither source said: read back as admin_roles > 0
-- when that is known, otherwise unknown.
alter table seat_hygiene add column is_admin boolean;
