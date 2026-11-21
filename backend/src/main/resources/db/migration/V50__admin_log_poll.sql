-- Admin-log poll spec (2026-11-21) §2.3, §4.3, §5. Expand-only: one new table, one nullable column, one widened check. V49 is a
-- parallel branch's; this one is V50 whichever merges first. Disconnect removes everything with the tenant.

-- The latest daily read of the admin and login logs, one row per tenant (ruling 862). poll_date: the tenant-zone day claimed,
-- before any request (ruling 854). base_scan_job_id: the latest finished scan at the claim; the row goes with it. fetched false:
-- claimed and not (yet, or ever) stored; unavailable_reason says why (codes only).
create table admin_log_poll (
    tenant_id           uuid        not null primary key references tenant(id) on delete cascade,
    poll_date           date        not null,
    claimed_at          timestamptz not null,
    base_scan_job_id    uuid        not null,
    fetched             boolean     not null default false,
    unavailable_reason  text,
    read_from           timestamptz,
    window_end          timestamptz,
    read_events         text[]      not null default '{}',
    unread_events       text[]      not null default '{}',
    not_readable_events text[]      not null default '{}',
    constraint admin_log_poll_reason_ck check (unavailable_reason is null or char_length(unavailable_reason) <= 120),
    foreign key (tenant_id, base_scan_job_id) references scan_job (tenant_id, id) on delete cascade
);

-- The tenant-zone day a same-day alert counted this event (ruling 874); null: never in an alert. Gone with the event.
alter table admin_log_event add column alerted_on date;

-- The same-day alert is a routine of its own (ruling 869), off until an admin switches it on.
alter table agent_routine drop constraint agent_routine_kind_ck;
alter table agent_routine add constraint agent_routine_kind_ck
    check (kind in ('WEEKLY_BRIEFING', 'RENEWAL_COUNTDOWN', 'CHANGES', 'MONTHLY_SAVINGS_STATEMENT', 'ADMIN_ALERT'));
