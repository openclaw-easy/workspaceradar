-- Is the whole domain on a bigger edition than it needs (docs/FEATURES.md, feature 15)? The two
-- facts a scan measures: the domain's pooled storage (customer usage report) and whether Vault was
-- used. No personal data: domain-level totals only. The recommendation itself is computed when read,
-- so a price or plan the admin changes later applies at once.
create table edition_scan (
    scan_job_id         uuid primary key,
    tenant_id           uuid    not null references tenant(id) on delete cascade,
    storage_fetched     boolean not null,
    storage_report_date date,
    used_mb             bigint  check (used_mb >= 0),
    total_mb            bigint  check (total_mb >= 0),
    storage_unavailable_reason text,
    -- Null when Vault use could not be checked: unknown, never "not used".
    vault_used          boolean,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index edition_scan_tenant_idx on edition_scan (tenant_id);
