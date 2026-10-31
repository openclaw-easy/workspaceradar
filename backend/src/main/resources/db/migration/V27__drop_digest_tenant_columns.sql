-- contract-migration: the change digest was removed in V25 (agent step 1, 2026-10-28); release d7f2d95 is live and its TenantRepository no longer selects these two columns, so the image deploy.sh can roll back to does not read them either.
-- V25 kept them for one release because the image before d7f2d95 still read them. That image can
-- no longer be rolled back to, so the two columns go now.

alter table tenant drop column digest_recipient;
alter table tenant drop column digest_opted_in_at;
