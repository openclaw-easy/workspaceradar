-- contract-migration: the change digest is replaced by the agent's CHANGES routine (agent step 1, ruling 2026-10-28); no release from this branch on reads digest_outbox or the two tenant columns, and there is no live digest data to keep.
-- Numbered V25: the session tables follow as V26.

drop table digest_outbox;
alter table tenant drop column digest_recipient;
alter table tenant drop column digest_opted_in_at;
