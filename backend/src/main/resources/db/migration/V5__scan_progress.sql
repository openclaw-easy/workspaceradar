-- When a scan last made progress. StaleJobReaper judges a job abandoned by this, not by
-- started_at: a job that waited in the executor queue, or whose early stages were slow, is
-- still alive if it recently moved on, and reaping it would delete a correct result.
-- Stamped at creation, when the pipeline picks the job up, and at every stage boundary.

alter table scan_job add column last_progress_at timestamptz not null default now();

create index scan_job_in_flight_progress_idx on scan_job (last_progress_at)
    where status in ('QUEUED', 'ROSTER_READY');
