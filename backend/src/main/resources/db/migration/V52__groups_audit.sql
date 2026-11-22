-- Groups audit spec (2026-11-21) §3. Expand-only: two new tables. Disconnect removes them with the tenant; each follows its scan
-- (retention prunes scan_job, a failed scan's rows are cleared). Organisation data only (ruling 957): a group's address and name,
-- six setting values, counts, the domains of outside members (at most five a group) and the seat ids of leavers who are still
-- members. No member address, no member id, no outside person is ever stored here.

-- One row per scan whose groups read ran. Each status: READ, PARTIAL, NOT_GRANTED, NOT_ENABLED (the Groups Settings API is off in
-- our Google Cloud project), PERMISSION_DENIED or FAILED. list_status: the group list; settings_status and members_status: what was
-- read of the examined groups (the first 200 by address, ruling 953). reason: codes only (TIME_BUDGET, PAGE_CAP, HTTP_404, ...).
-- absent_groups: group addresses an open groups finding named that this scan's complete group list no longer has (ruling 994): they
-- drop out of the finding. Organisation data, at most 500.
create table groups_audit_scan (
    scan_job_id      uuid        not null primary key,
    tenant_id        uuid        not null references tenant(id) on delete cascade,
    list_status      text        not null,
    settings_status  text        not null,
    members_status   text        not null,
    reason           text,
    groups_listed    int         not null default 0,
    list_complete    boolean     not null default false,
    groups_examined  int         not null default 0,
    settings_read    int         not null default 0,
    members_read     int         not null default 0,
    members_partial  int         not null default 0,
    absent_groups    text[]      not null default '{}',
    read_at          timestamptz not null,
    constraint groups_audit_scan_status_ck check (
        list_status in ('READ', 'PARTIAL', 'NOT_GRANTED', 'NOT_ENABLED', 'PERMISSION_DENIED', 'FAILED')
        and settings_status in ('READ', 'PARTIAL', 'NOT_GRANTED', 'NOT_ENABLED', 'PERMISSION_DENIED', 'FAILED')
        and members_status in ('READ', 'PARTIAL', 'NOT_GRANTED', 'NOT_ENABLED', 'PERMISSION_DENIED', 'FAILED')
    ),
    constraint groups_audit_scan_reason_ck check (reason is null or char_length(reason) <= 120),
    constraint groups_audit_scan_absent_ck check (cardinality(absent_groups) <= 500),
    constraint groups_audit_scan_counts_ck check (
        groups_listed >= 0 and groups_examined >= 0 and groups_examined <= groups_listed and settings_read between 0 and groups_examined
        and members_read >= 0 and members_partial >= 0 and members_read + members_partial <= groups_examined
    ),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index groups_audit_scan_tenant_idx on groups_audit_scan (tenant_id);

-- One row per examined group. The six setting columns are null unless settings_read (and each is null when Google sent an unknown
-- shape: unknown, never "closed"). members_read: READ, PARTIAL (first pages only) or UNREAD; the counts are of what was read.
-- outside_domains: at most five, the most members first (ruling 959); more_outside_domains: the rest, counted. leaver_seat_ids: seats
-- the scan's directory lists as suspended or archived that are direct members (ruling 961); leaver_owners: how many of them own it.
create table groups_audit_group (
    tenant_id                uuid    not null references tenant(id) on delete cascade,
    scan_job_id              uuid    not null,
    group_email              text    not null,
    group_name               text,
    direct_members           int,
    settings_read            boolean not null default false,
    who_can_join             text,
    who_can_view_group       text,
    who_can_view_membership  text,
    who_can_post             text,
    allow_external           boolean,
    members_read             text    not null default 'UNREAD',
    members_seen             int     not null default 0,
    owners                   int     not null default 0,
    leaver_owners            int     not null default 0,
    outside_members          int     not null default 0,
    outside_domains          text[]  not null default '{}',
    more_outside_domains     int     not null default 0,
    leaver_seat_ids          uuid[]  not null default '{}',
    constraint groups_audit_group_key unique (tenant_id, scan_job_id, group_email),
    constraint groups_audit_group_email_ck check (char_length(group_email) between 3 and 320 and position('@' in group_email) > 1),
    constraint groups_audit_group_name_ck check (group_name is null or char_length(group_name) between 1 and 120),
    constraint groups_audit_group_members_ck check (members_read in ('READ', 'PARTIAL', 'UNREAD')),
    constraint groups_audit_group_counts_ck check (
        (direct_members is null or direct_members >= 0) and members_seen >= 0 and owners between 0 and members_seen
        and leaver_owners between 0 and owners and outside_members between 0 and members_seen and more_outside_domains >= 0
        and cardinality(outside_domains) <= 5
    ),
    constraint groups_audit_group_settings_ck check (
        settings_read or (who_can_join is null and who_can_view_group is null and who_can_view_membership is null
                          and who_can_post is null and allow_external is null)
    ),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
-- No separate index: the unique key starts with (tenant_id, scan_job_id), which every read and delete uses.
