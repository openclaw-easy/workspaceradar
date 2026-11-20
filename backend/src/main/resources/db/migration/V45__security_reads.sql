-- Settings audit spec (2026-11-20) §1.6. Expand-only: four new tables. Disconnect removes them with the tenant; each follows
-- its scan (retention prunes scan_job, a failed scan's rows are cleared). V44 is taken by a parallel branch.

-- One row per scan whose security reads were on for the tenant, as admin_log_scan: what this scan could read. A type in none
-- of the three lists was not asked. org_units/settings/roles: READ, PARTIAL (settings: some types read), NOT_GRANTED (the
-- scope is not held, no request made), NOT_ENABLED, PERMISSION_DENIED (Google answered 401/403), FAILED (anything else).
create table security_read_scan (
    scan_job_id         uuid        not null primary key,
    tenant_id           uuid        not null references tenant(id) on delete cascade,
    org_units           text        not null,
    settings            text        not null,
    roles               text        not null,
    read_types          text[]      not null default '{}',
    unread_types        text[]      not null default '{}',
    not_readable_types  text[]      not null default '{}',
    read_at             timestamptz not null,
    constraint security_read_scan_org_units_ck check (org_units in ('READ', 'NOT_GRANTED', 'NOT_ENABLED', 'PERMISSION_DENIED', 'FAILED')),
    constraint security_read_scan_settings_ck check (settings in ('READ', 'PARTIAL', 'NOT_GRANTED', 'NOT_ENABLED', 'PERMISSION_DENIED', 'FAILED')),
    constraint security_read_scan_roles_ck check (roles in ('READ', 'NOT_GRANTED', 'NOT_ENABLED', 'PERMISSION_DENIED', 'FAILED')),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index security_read_scan_tenant_idx on security_read_scan (tenant_id);

-- The org-unit tree as this scan read it. Ids normalised (no 'id:' or 'orgUnits/'); the path is text an admin typed.
create table org_unit_seen (
    tenant_id    uuid not null references tenant(id) on delete cascade,
    scan_job_id  uuid not null,
    org_unit_id  text not null,
    path         text not null,
    parent_id    text,
    primary key (scan_job_id, org_unit_id),
    constraint org_unit_seen_path_ck check (char_length(path) <= 500),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index org_unit_seen_tenant_idx on org_unit_seen (tenant_id);

-- One verdict per check and org unit, for the checks this scan read fully. facts: whitelisted reduced values only (ruling 378).
create table setting_verdict (
    tenant_id         uuid  not null references tenant(id) on delete cascade,
    scan_job_id       uuid  not null,
    check_id          text  not null,
    org_unit_id       text  not null,
    verdict           text  not null,
    source            text  not null,
    facts             jsonb not null default '{}',
    exceptions        int   not null default 0,
    risky_exceptions  int   not null default 0,
    unknown_reason    text,
    primary key (scan_job_id, check_id, org_unit_id),
    constraint setting_verdict_check_ck check (check_id in ('TWO_SV', 'AUTO_FORWARDING', 'MAIL_APPS', 'THIRD_PARTY_APPS', 'DRIVE_SHARING', 'MARKETPLACE')),
    constraint setting_verdict_verdict_ck check (verdict in ('RISKY', 'OK', 'UNKNOWN')),
    constraint setting_verdict_source_ck check (source in ('POLICY', 'DEFAULT', 'EVIDENCE', 'NONE')),
    constraint setting_verdict_facts_size_ck check (octet_length(facts::text) <= 2000),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index setting_verdict_tenant_idx on setting_verdict (tenant_id);

-- Every admin role assignment as this scan read it. seat_id only for a USER assignment matched to a seat; scope_org_unit_id
-- null is the whole domain. super_admin_role/system_role null: roles.list did not name the role. group_ordinal numbers the
-- distinct groups within this scan only (1, 2, ...), so groups can be counted; it is never Google's group id nor derived from it.
create table role_assignment_seen (
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    scan_job_id        uuid        not null,
    assignment_id      text        not null,
    role_name          text        not null,
    super_admin_role   boolean,
    system_role        boolean,
    assignee_kind      text        not null,
    seat_id            uuid,
    scope_org_unit_id  text,
    conditional        boolean     not null,
    expires_at         timestamptz,
    group_ordinal      int,
    primary key (scan_job_id, assignment_id),
    constraint role_assignment_seen_name_ck check (char_length(role_name) <= 100),
    constraint role_assignment_seen_kind_ck check (assignee_kind in ('SEAT', 'GROUP', 'UNMATCHED')),
    constraint role_assignment_seen_group_ck check ((assignee_kind = 'GROUP') = (group_ordinal is not null) and (group_ordinal is null or group_ordinal > 0)),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    foreign key (tenant_id, seat_id) references seat (tenant_id, id) on delete set null (seat_id)
);
create index role_assignment_seen_tenant_idx on role_assignment_seen (tenant_id);
create index role_assignment_seen_seat_idx on role_assignment_seen (tenant_id, seat_id);
