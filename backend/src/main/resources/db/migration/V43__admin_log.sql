-- Spec 2026-11-19 (admin log) §1.3. Expand-only: two new tables. Disconnect removes them with the tenant.

-- One row per scan, as addon_scan and forwarding_scan: what this scan's read of the admin log could see. A name in neither
-- read_events list nor the others was not asked. fetched false: the stage failed as a whole. window_end: when the read ran;
-- each group's window starts window_end minus its length (180 days, settings 35).
create table admin_log_scan (
    scan_job_id         uuid        not null primary key,
    tenant_id           uuid        not null references tenant(id) on delete cascade,
    fetched             boolean     not null,
    unavailable_reason  text,
    window_end          timestamptz not null,
    read_events         text[]      not null default '{}',
    unread_events       text[]      not null default '{}',
    not_readable_events text[]      not null default '{}',
    unmatched_targets   int         not null default 0,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index admin_log_scan_tenant_idx on admin_log_scan (tenant_id);

-- One row per Google event, deduped across scans by Google's own identity. Who and whom are seat ids, never addresses; an
-- outside actor keeps only its domain. first_seen_at: the window_end of the scan that first stored the event (ruling 199).
create table admin_log_event (
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    event_key          text        not null,
    event_name         text        not null,
    event_group        text        not null,
    occurred_at        timestamptz not null,
    actor_kind         text        not null,
    actor_seat_id      uuid,
    actor_domain       text,
    target_seat_id     uuid,
    target_kind        text        not null,
    details            jsonb       not null default '{}',
    first_scan_job_id  uuid        not null,
    first_seen_at      timestamptz not null,
    primary key (tenant_id, event_key),
    constraint admin_log_event_group_ck check (event_group in ('ACCOUNTS', 'OFFBOARDING', 'ADMIN_ACCESS', 'MAIL_ACCESS', 'SIGN_IN', 'APP_ACCESS', 'LICENSING', 'SETTINGS')),
    constraint admin_log_event_actor_ck check (actor_kind in ('SEAT', 'OUTSIDE', 'SYSTEM', 'UNKNOWN')),
    constraint admin_log_event_target_ck check (target_kind in ('SEAT', 'UNMATCHED', 'NONE')),
    constraint admin_log_event_details_size_ck check (octet_length(details::text) <= 4000),
    foreign key (tenant_id, first_scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    foreign key (tenant_id, target_seat_id) references seat (tenant_id, id) on delete set null (target_seat_id),
    foreign key (tenant_id, actor_seat_id) references seat (tenant_id, id) on delete set null (actor_seat_id)
);
create index admin_log_event_occurred_idx on admin_log_event (tenant_id, occurred_at);
create index admin_log_event_target_idx on admin_log_event (tenant_id, target_seat_id);
create index admin_log_event_actor_idx on admin_log_event (tenant_id, actor_seat_id);
create index admin_log_event_first_scan_idx on admin_log_event (tenant_id, first_scan_job_id);
