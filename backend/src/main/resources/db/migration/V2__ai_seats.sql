-- Batch 4, feature 1: AI seat utilisation. One row per scan describing whether the AI view could
-- be built at all, and one row per paid AI add-on seat with its verdict.
--
-- Both are tenant-scoped with ON DELETE CASCADE from tenant, so disconnect removes them;
-- DisconnectTest checks every table with a tenant_id column rather than trusting this line.
--
-- Data minimisation: only a per-user COUNT of Gemini events and the LATEST event time are
-- stored here. What the events were (app, feature, action) is not kept; the raw responses live
-- in scan_evidence for its 30-day retention only, as every other Google response does.

create table ai_scan (
    scan_job_id          uuid primary key references scan_job(id) on delete cascade,
    tenant_id            uuid        not null references tenant(id) on delete cascade,
    -- False when the add-on listing could not be read. Then there are no ai_seat rows, and that
    -- must be shown as "could not check", never as "no AI seats".
    assignments_fetched  boolean     not null,
    -- Null when there were no AI seats to judge, so the activity log was never needed.
    activity_fetched     boolean,
    unavailable_reason   text,
    window_start         timestamptz,
    window_end           timestamptz,
    window_degraded      boolean     not null default false,
    unmatched_assignments int        not null default 0
);
create index ai_scan_tenant_idx on ai_scan (tenant_id);

create table ai_seat (
    scan_job_id          uuid        not null references scan_job(id) on delete cascade,
    seat_id              uuid        not null references seat(id) on delete cascade,
    tenant_id            uuid        not null references tenant(id) on delete cascade,
    product_id           text        not null,
    sku_id               text        not null,
    sku_name             text        not null,
    verdict              text        not null,
    not_judged_reason    text,
    gemini_event_count   int,
    last_gemini_activity_at timestamptz,
    monthly_amount_minor bigint      check (monthly_amount_minor >= 0),
    currency             char(3)     not null,
    price_provenance     text        not null,
    primary key (scan_job_id, seat_id, sku_id)
);
create index ai_seat_tenant_idx on ai_seat (tenant_id);
