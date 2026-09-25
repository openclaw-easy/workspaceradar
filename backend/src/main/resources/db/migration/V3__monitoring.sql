-- Growth feature 2 (docs/FEATURES.md, Batch 4): continuous monitoring and history.

-- Scheduled weekly rescans are on by default for a connected tenant, and the admin can turn them
-- off. Off means no Google call happens without the admin asking for it.
alter table tenant add column monitoring_enabled boolean not null default true;

-- Who started a scan: the admin (MANUAL) or the monitoring sweep (SCHEDULED). Shown in the
-- history, so an admin can tell a scan they did not start from one they did.
alter table scan_job add column trigger text not null default 'MANUAL';
alter table scan_job add constraint scan_job_trigger_ck check (trigger in ('MANUAL', 'SCHEDULED'));

create index if not exists scan_job_tenant_started_idx on scan_job (tenant_id, started_at);
