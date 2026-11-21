-- Token log spec (2026-11-21) §2.2, §4. Expand-only: two new tables. Disconnect removes them with the tenant; each follows its
-- scan (retention prunes scan_job, a failed scan's rows are cleared). No address, no scope and no Google message is ever stored
-- here (rulings 809, 819): per app, its client ID, its name, counts and dates; per scan, states, codes and counts.

-- One row per scan whose token read ran. fetched false: refused, unread as a whole, or the stage threw.
-- unavailable_reason: codes only (PERMISSION_DENIED, REFUSED:HTTP_403:{reason}, TOKEN_LOG_STAGE_ERROR, ...).
-- unattributed_*: per event name, events with neither a usable client ID nor an app name (rulings 821, 830): a part says "nobody"
-- only when its own count is zero. more_apps: apps past the 200 kept.
create table token_log_scan (
    scan_job_id          uuid        not null primary key,
    tenant_id            uuid        not null references tenant(id) on delete cascade,
    fetched              boolean     not null,
    unavailable_reason   text,
    window_start         timestamptz not null,
    window_end           timestamptz not null,
    read_events          text[]      not null default '{}',
    partial_events       text[]      not null default '{}',
    unread_events        text[]      not null default '{}',
    not_readable_events  text[]      not null default '{}',
    events_seen          int         not null default 0,
    unattributed_requests int        not null default 0,
    unattributed_grants  int         not null default 0,
    unattributed_revokes int         not null default 0,
    more_apps            int         not null default 0,
    constraint token_log_scan_reason_ck check (unavailable_reason is null or char_length(unavailable_reason) <= 120),
    constraint token_log_scan_window_ck check (window_start <= window_end),
    constraint token_log_scan_counts_ck check (
        events_seen >= 0 and unattributed_requests >= 0 and unattributed_grants >= 0 and unattributed_revokes >= 0 and more_apps >= 0
    ),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index token_log_scan_tenant_idx on token_log_scan (tenant_id);

-- One row per app the read counted anything for, at most 200 a scan. client_id: Google's, only when it has the shape of one
-- (ruling 808); app_name: the latest name Google gave, at most 200 characters. requesters, granters: distinct people, counted in
-- memory and never stored as anyone (ruling 809); revokes has no people count (ruling 810). unidentified_requests,
-- unidentified_grants: events that named nobody, so the people count is "at least" (ruling 831). Each date is set exactly when its
-- count is above zero.
create table token_log_app (
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    scan_job_id        uuid        not null,
    client_id          text,
    app_name           text,
    requests           int         not null default 0,
    requesters         int         not null default 0,
    unidentified_requests int      not null default 0,
    last_requested_at  timestamptz,
    grants             int         not null default 0,
    granters           int         not null default 0,
    unidentified_grants int        not null default 0,
    last_granted_at    timestamptz,
    revokes            int         not null default 0,
    last_revoked_at    timestamptz,
    constraint token_log_app_key unique nulls not distinct (tenant_id, scan_job_id, client_id, app_name),
    constraint token_log_app_named_ck check (client_id is not null or app_name is not null),
    constraint token_log_app_client_ck check (client_id is null or client_id ~ '^[A-Za-z0-9._-]{1,200}$'),
    constraint token_log_app_name_ck check (app_name is null or char_length(app_name) between 1 and 200),
    constraint token_log_app_counts_ck check (
        requests >= 0 and requesters >= 0 and requesters <= requests and grants >= 0 and granters >= 0 and granters <= grants
        and unidentified_requests >= 0 and unidentified_requests <= requests and unidentified_grants >= 0 and unidentified_grants <= grants
        and revokes >= 0 and requests + grants + revokes > 0
    ),
    constraint token_log_app_dates_ck check (
        (requests > 0) = (last_requested_at is not null) and (grants > 0) = (last_granted_at is not null)
        and (revokes > 0) = (last_revoked_at is not null)
    ),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
-- No separate index: the unique key above starts with (tenant_id, scan_job_id), which every read and delete uses (ruling 832).
