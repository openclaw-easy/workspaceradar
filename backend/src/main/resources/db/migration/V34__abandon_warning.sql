-- When the one warning before the abandoned-domain deletion went out (RetentionScheduler): a domain
-- is deleted only 30 days after it, and opening the app clears it. Expand-only: a release from before
-- this column simply never reads it. Numbered V40 so it cannot collide with the review batches.
alter table tenant add column abandon_warned_at timestamptz;
