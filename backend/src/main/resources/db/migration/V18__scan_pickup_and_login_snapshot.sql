-- Audit 2026-10-10 (scan pipeline and persistence). Expand-only: one nullable column and two
-- added with a default, so a release from before this migration keeps working against it.

-- When an executor thread actually picked the job up. Null while it waits in a queue, which is
-- not abandonment: StaleJobReaper judges a never-picked-up QUEUED job on a much longer bound,
-- and an admin's scan may supersede a scheduled one still waiting. Rows from before this
-- migration, and jobs an older release runs, stay null and get the longer bound.
alter table scan_job add column picked_up_at timestamptz;

-- The seat's Directory lastLoginTime as this scan's roster read it. seat.last_login_time is
-- overwritten by every later roster stage, so an older scan's "last-login would have got this
-- wrong" figure drifted. last_login_captured tells a snapshotted null ("never logged in") from
-- a row written before this column existed, which falls back to the seat's current value.
alter table dormancy_verdict add column last_login_time timestamptz;
alter table dormancy_verdict add column last_login_captured boolean not null default false;
