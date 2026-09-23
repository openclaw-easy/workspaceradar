create table tenant (
    id                uuid primary key,
    google_customer_id text        not null unique,
    primary_domain    text         not null,
    currency          char(3)      not null default 'EUR',
    plan_type         text         not null default 'UNKNOWN',
    plan_declared_at  timestamptz,
    renewal_date      date,
    created_at        timestamptz  not null default now(),
    constraint tenant_plan_type_ck check (plan_type in ('FLEXIBLE','ANNUAL_COMMITMENT','UNKNOWN'))
);

create table oauth_credential (
    tenant_id               uuid primary key references tenant(id) on delete cascade,
    admin_email             text        not null,
    refresh_token_encrypted bytea       not null,
    granted_scopes          text[]      not null,
    created_at              timestamptz not null default now(),
    updated_at              timestamptz not null default now()
);

create table scan_job (
    id                  uuid primary key,
    tenant_id           uuid        not null references tenant(id) on delete cascade,
    status              text        not null,
    usage_snapshot_date date,
    threshold_days      int         not null,
    started_at          timestamptz not null default now(),
    roster_ready_at     timestamptz,
    finished_at         timestamptz,
    error_code          text,
    error_detail        text,
    -- Stage-1 roster figures, written once by RosterStage.run alongside ROSTER_READY: the
    -- COMMITTED spend across every priced licence on the roster right now. This is
    -- deliberately not on savings_line -- savings_line means one thing only, a dormant
    -- seat's reclaimable licence line, written solely by stage 2 (DormancyStage). Null until
    -- the roster stage completes.
    seat_count               int,
    committed_monthly_minor  bigint check (committed_monthly_minor >= 0),
    unpriced_seat_count      int,
    -- Task 19 fix round 2: the facts ReclamationCalculator.calculate actually computed --
    -- which dates it sampled and which it actually fetched -- persisted rather than left for
    -- a reader to re-derive or infer. Nullable because they do not exist until the dormancy
    -- stage completes (written from the same ReclamationResult inside the verdicts transaction;
    -- see ScanResultRepository.saveScanResults). Without this, GET /api/v1/seats/{id}/signals had to
    -- (a) re-derive sampled dates from ReclamationCalculator.sampleDates, which only stays
    -- correct for a historical job as long as that formula never changes, and (b) infer
    -- "fetched" from seat_activity row presence, which is wrong for any seat a fetched report
    -- simply said nothing about (ActivitySignalMapper.map skips a signal entirely when a
    -- parameter key is absent from Google's response) -- rendering a genuinely-fetched, empty
    -- report as "never fetched", the exact conflation this endpoint exists to prevent.
    sampled_dates            date[],
    fetched_dates            date[],
    constraint scan_job_status_ck check (status in ('QUEUED','ROSTER_READY','COMPLETE','PARTIAL','FAILED'))
);
create index scan_job_tenant_idx on scan_job (tenant_id, started_at desc);

-- Seat identity is stable across scans (spec section 6 amendment, 2026-09-22).
create table seat (
    id              uuid primary key,
    tenant_id       uuid        not null references tenant(id) on delete cascade,
    google_user_id  text        not null,
    primary_email   text        not null,
    suspended       boolean     not null,
    archived        boolean     not null,
    org_unit_path   text        not null,
    creation_time   timestamptz not null,
    last_login_time timestamptz,
    first_seen_at   timestamptz not null default now(),
    last_seen_at    timestamptz not null default now(),
    unique (tenant_id, google_user_id)
);
create index seat_tenant_idx on seat (tenant_id);

create table seat_licence (
    id          uuid primary key,
    tenant_id   uuid not null references tenant(id) on delete cascade,
    scan_job_id uuid not null references scan_job(id) on delete cascade,
    seat_id     uuid not null references seat(id) on delete cascade,
    product_id  text not null,
    sku_id      text not null,
    sku_name    text not null,
    unique (scan_job_id, seat_id, sku_id)
);
create index seat_licence_scan_idx on seat_licence (scan_job_id);
create index seat_licence_tenant_idx on seat_licence (tenant_id);

-- raw_value was dropped here (item 11 of the batch-2 fix wave, editing V1 rather than adding
-- a migration -- nothing is deployed): it was never populated by any insert, and
-- scan_evidence already holds the raw parameter values via UsageReportRow.parameters, so an
-- always-null column here would only ever have been a lie in the schema.
create table seat_activity (
    id             uuid primary key,
    tenant_id      uuid        not null references tenant(id) on delete cascade,
    scan_job_id    uuid        not null references scan_job(id) on delete cascade,
    seat_id        uuid        not null references seat(id) on delete cascade,
    signal_key     text        not null,
    report_date    date        not null,
    last_active_at timestamptz
);
create index seat_activity_scan_seat_idx on seat_activity (scan_job_id, seat_id);
create index seat_activity_tenant_idx on seat_activity (tenant_id);

create table dormancy_verdict (
    scan_job_id       uuid        not null references scan_job(id) on delete cascade,
    seat_id           uuid        not null references seat(id) on delete cascade,
    tenant_id         uuid        not null references tenant(id) on delete cascade,
    state             text        not null,
    last_activity_at  timestamptz,
    days_inactive     int,
    threshold_days    int         not null,
    determining_signal text,
    confidence        text        not null,
    suspended         boolean     not null,
    primary key (scan_job_id, seat_id),
    constraint dormancy_state_ck check (state in ('DORMANT','ACTIVE','UNKNOWN')),
    constraint dormancy_confidence_ck check (confidence in ('HIGH','DEGRADED'))
);
create index dormancy_verdict_tenant_idx on dormancy_verdict (tenant_id);

-- Maintained list prices. More than one source can publish a price for the same
-- (sku_id, currency, effective_from) -- PricingEngine's tie-break on `source` exists
-- precisely because that is a legitimate, not an erroneous, state -- so `source` is
-- part of the key, not just a descriptive column.
create table sku_price (
    sku_id                   text    not null,
    currency                 char(3) not null,
    monthly_list_price_minor bigint  not null check (monthly_list_price_minor >= 0),
    source                   text    not null,
    effective_from           date    not null,
    primary key (sku_id, currency, effective_from, source)
);

create table tenant_sku_price_override (
    tenant_id           uuid        not null references tenant(id) on delete cascade,
    sku_id              text        not null,
    currency            char(3)     not null,
    monthly_price_minor bigint      not null check (monthly_price_minor >= 0),
    declared_by         text        not null,
    declared_at         timestamptz not null default now(),
    primary key (tenant_id, sku_id)
);

-- Written solely by stage 2 (DormancyStage): one row per priced licence on a seat found
-- DORMANT. Never the roster's committed-spend figure -- see scan_job's own columns for that.
create table savings_line (
    scan_job_id          uuid    not null references scan_job(id) on delete cascade,
    seat_id              uuid    not null references seat(id) on delete cascade,
    tenant_id            uuid    not null references tenant(id) on delete cascade,
    sku_id               text    not null,
    monthly_amount_minor bigint  check (monthly_amount_minor >= 0),
    currency             char(3) not null,
    price_provenance     text    not null,
    realisable_now       boolean not null,
    -- Task 19: when this line was (re)computed. Defaulted rather than caller-supplied -- every
    -- insert (initial scan or SavingsRecomputeService's delete-then-insert on a price override)
    -- gets a fresh timestamp with no extra plumbing, which is what lets a dashboard left open
    -- across an override tell a recomputed figure from a stale one via SavingsDto.pricedAt.
    priced_at            timestamptz not null default now(),
    primary key (scan_job_id, seat_id, sku_id),
    constraint savings_provenance_ck check (price_provenance in ('ADMIN_DECLARED','LIST_PRICE_ESTIMATE','UNPRICED')),
    -- An amount is present exactly when the licence is priced. Mirrors PricedLicence's
    -- init invariant so the database cannot hold a state the domain forbids.
    constraint savings_amount_matches_provenance_ck
        check ((monthly_amount_minor is null) = (price_provenance = 'UNPRICED'))
);
create index savings_line_tenant_idx on savings_line (tenant_id);

create table scan_evidence (
    id             uuid primary key,
    tenant_id      uuid        not null references tenant(id) on delete cascade,
    scan_job_id    uuid        not null references scan_job(id) on delete cascade,
    api            text        not null,
    endpoint       text        not null,
    request_params jsonb       not null,
    response_body  jsonb       not null,
    http_status    int         not null,
    fetched_at     timestamptz not null default now()
);
create index scan_evidence_scan_idx on scan_evidence (scan_job_id);
create index scan_evidence_fetched_idx on scan_evidence (fetched_at);
create index scan_evidence_tenant_idx on scan_evidence (tenant_id);
