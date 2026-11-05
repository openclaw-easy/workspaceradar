-- Leaver check (spec 2026-11-05 section 5): how much storage each suspended account holding a licence
-- used, from that user's own usage report for accounts:used_quota_in_mb under admin.reports.usage.readonly, a scope
-- already held. Read and kept for those accounts only, never for any other.
--
-- A row is a known figure: a seat with no row is unknown, which is never zero. So used_mb is not
-- null, and a negative value never gets this far. Both foreign keys are tenant-scoped (V9), so a
-- pruned scan, a pruned seat and a disconnected tenant each take their rows with them.
create table seat_leaver_storage (
    scan_job_id uuid   not null,
    seat_id     uuid   not null,
    tenant_id   uuid   not null references tenant(id) on delete cascade,
    used_mb     bigint not null check (used_mb >= 0),
    -- The day the figure was read for: up to five days before the scan's snapshot.
    report_date date   not null,
    primary key (scan_job_id, seat_id),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    foreign key (tenant_id, seat_id) references seat (tenant_id, id) on delete cascade
);
create index seat_leaver_storage_tenant_idx on seat_leaver_storage (tenant_id);
