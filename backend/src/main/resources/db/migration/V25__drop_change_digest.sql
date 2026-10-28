-- contract-migration: the change digest is replaced by the agent's CHANGES routine (agent step 1, ruling 2026-10-28); no release from this branch on reads digest_outbox, and there is no live digest data to keep.
-- Numbered V25: the session tables follow as V26.
--
-- Only the outbox goes now. tenant.digest_recipient and tenant.digest_opted_in_at stay for one
-- release: the previous image's TenantRepository selects them, and infra/lightsail/deploy.sh's
-- automatic rollback starts that image against this schema. The next release drops them in its
-- own contract migration, once no image that reads them can be rolled back to.

drop table digest_outbox;
