-- AI insights Phase 1 (docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md §3.3).
-- One stored brief per scan; deleted with its scan by retention and with its tenant by disconnect.
-- scan_job_id has no inline `references scan_job(id)` -- unlike V2/V4's ai_scan/hygiene_scan,
-- this table is created after V9, whose tenant-scoped foreign key rule ("every seat_id and
-- scan_job_id foreign key includes tenant_id" -- MigrationTest) applies from the start here.
-- The composite foreign key below is the only reference to scan_job.
create table scan_brief (
    scan_job_id    uuid primary key,
    tenant_id      uuid        not null references tenant(id) on delete cascade,
    facts_hash     text        not null,
    facts_json     jsonb       not null,
    text_json      jsonb       not null,
    written_by     text        not null check (written_by in ('AI', 'TEMPLATE')),
    model_id       text,
    prompt_version text,
    created_at     timestamptz not null default now(),
    ai_retry_after timestamptz,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index scan_brief_tenant_idx on scan_brief (tenant_id);

-- Every AI attempt, successful or not, for the per-tenant daily cap. Pruned after 2 days.
create table brief_ai_attempt (
    id           bigserial primary key,
    tenant_id    uuid        not null references tenant(id) on delete cascade,
    attempted_at timestamptz not null default now()
);
create index brief_ai_attempt_tenant_idx on brief_ai_attempt (tenant_id, attempted_at);
