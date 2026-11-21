-- Admin-log poll spec (2026-11-21) §2.3, §4.3, §5. Expand-only: one new table, two new admin_log_event columns (provisional, with
-- a default; alerted_on, nullable) and one widened check. V49 is the token-log branch's, which merges and deploys first (ruling
-- 894). Disconnect removes everything with the tenant.

-- The daily read of the admin and login logs, one row per tenant (ruling 862). Two parts, written apart (ruling 880): the claim
-- of today (poll_date, claimed_at, base_scan_job_id, unavailable_reason), taken before any request (ruling 854); and the last
-- read that was stored (stored_on onwards), which only a stored read replaces, so a failed day never blanks the day before.
-- unavailable_reason: why today's claimed read was not stored (codes only).
create table admin_log_poll (
    tenant_id               uuid        not null primary key references tenant(id) on delete cascade,
    poll_date               date        not null,
    claimed_at              timestamptz not null,
    base_scan_job_id        uuid        not null,
    unavailable_reason      text,
    stored_on               date,
    stored_base_scan_job_id uuid,
    read_from               timestamptz,
    window_end              timestamptz,
    read_events             text[]      not null default '{}',
    unread_events           text[]      not null default '{}',
    not_readable_events     text[]      not null default '{}',
    constraint admin_log_poll_reason_ck check (unavailable_reason is null or char_length(unavailable_reason) <= 120),
    foreign key (tenant_id, base_scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    foreign key (tenant_id, stored_base_scan_job_id) references scan_job (tenant_id, id) on delete set null (stored_base_scan_job_id)
);

-- Ruling 881: a row the daily read stored without matching every address it names. The next scan's read of the same event
-- replaces its who, whom and details with its own, once; a scan-stored row is never provisional.
alter table admin_log_event add column provisional boolean not null default false;

-- The tenant-zone day a same-day alert counted this event (ruling 874); null: never in an alert. Gone with the event.
alter table admin_log_event add column alerted_on date;

-- The same-day alert is a routine of its own (ruling 869), off until an admin switches it on.
alter table agent_routine drop constraint agent_routine_kind_ck;
alter table agent_routine add constraint agent_routine_kind_ck
    check (kind in ('WEEKLY_BRIEFING', 'RENEWAL_COUNTDOWN', 'CHANGES', 'MONTHLY_SAVINGS_STATEMENT', 'ADMIN_ALERT'));
