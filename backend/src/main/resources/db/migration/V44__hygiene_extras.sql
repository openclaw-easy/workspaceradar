-- Spec 2026-11-20 (hygiene extras). Expand-only: three nullable columns on seat_hygiene, one on hygiene_scan, five new tables,
-- and one check constraint replaced by a wider one (GOOGLE_FLAGGED). Disconnect removes every new row with the tenant; a pruned
-- scan or seat takes its rows (V9's tenant-scoped keys).

-- §1.2: the Accounts report's sign-in strength keys, read only when Google accepts them (strength_read). Null is unknown, and
-- every row written before this column reads as unknown.
alter table seat_hygiene add column two_sv_protected boolean;
alter table seat_hygiene add column passkeys_enrolled int check (passkeys_enrolled >= 0);
alter table seat_hygiene add column security_keys int check (security_keys >= 0);
alter table hygiene_scan add column strength_read boolean;

-- §1.2, §2.2: one row per scan of the admin-account read. fetched false: the stage failed as a whole. The over-cap counts are
-- the admins (25) and super admins (20) the scan did not ask about; they are unknown, never "not set".
create table admin_account_scan (
    scan_job_id           uuid    not null primary key,
    tenant_id             uuid    not null references tenant(id) on delete cascade,
    fetched               boolean not null,
    unavailable_reason    text,
    admins_over_cap       int     not null default 0 check (admins_over_cap >= 0),
    super_admins_over_cap int     not null default 0 check (super_admins_over_cap >= 0),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index admin_account_scan_tenant_idx on admin_account_scan (tenant_id);

-- One row per admin seat asked. Sign-in: the distinct second-step methods Google logged in 30 days and the latest phone-code
-- sign-in, kept only when the log was read (READ or PARTIAL). Recovery: presence only, never the address or the number; a
-- value is set only with recovery_state READ. A null state is "not asked".
create table admin_account_fact (
    scan_job_id        uuid        not null,
    seat_id            uuid        not null,
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    sign_in_state      text,
    sign_in_methods    text[]      not null default '{}',
    phone_code_at      timestamptz,
    recovery_state     text,
    recovery_email_set boolean,
    recovery_phone_set boolean,
    primary key (scan_job_id, seat_id),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    foreign key (tenant_id, seat_id) references seat (tenant_id, id) on delete cascade,
    constraint admin_account_fact_sign_in_ck check (sign_in_state in ('READ', 'PARTIAL', 'UNREAD')),
    constraint admin_account_fact_methods_ck check (
        sign_in_state in ('READ', 'PARTIAL') or (cardinality(sign_in_methods) = 0 and phone_code_at is null)),
    constraint admin_account_fact_recovery_ck check (recovery_state in ('READ', 'UNREAD')),
    constraint admin_account_fact_recovery_values_ck check (
        (recovery_state = 'READ' and recovery_email_set is not null and recovery_phone_set is not null)
        or (recovery_state is distinct from 'READ' and recovery_email_set is null and recovery_phone_set is null))
);
create index admin_account_fact_tenant_idx on admin_account_fact (tenant_id);

-- §3.3: one row per scan of the primary domain's public mail DNS. A status is null only when the stage did not run (fetched
-- false); UNKNOWN is a query that got no definite answer, never "missing". details: the SPF and DMARC records verbatim (cut to
-- 512 characters), up to 10 MX hosts; never a DKIM key.
create table mail_dns_scan (
    scan_job_id        uuid        not null primary key,
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    domain             text        check (char_length(domain) <= 255),
    fetched            boolean     not null,
    unavailable_reason text,
    checked_at         timestamptz,
    mx_status          text,
    spf_status         text,
    dmarc_status       text,
    dmarc_policy       text,
    dmarc_found_at     text        check (char_length(dmarc_found_at) <= 255),
    dkim_status        text,
    details            jsonb       not null default '{}',
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    constraint mail_dns_scan_mx_ck check (mx_status in ('GOOGLE', 'OTHER', 'NULL_MX', 'NONE', 'UNKNOWN')),
    constraint mail_dns_scan_spf_ck check (spf_status in ('MULTIPLE', 'PASS_ALL', 'GOOGLE', 'NOT_DIRECT', 'NONE', 'UNKNOWN')),
    constraint mail_dns_scan_dmarc_ck check (dmarc_status in ('MULTIPLE', 'INVALID', 'MONITOR', 'ENFORCED', 'NONE', 'UNKNOWN')),
    constraint mail_dns_scan_dmarc_policy_ck check (dmarc_policy in ('none', 'quarantine', 'reject')),
    constraint mail_dns_scan_dkim_ck check (dkim_status in ('FOUND', 'EMPTY_KEY', 'NOT_AT_DEFAULT', 'UNKNOWN')),
    constraint mail_dns_scan_details_size_ck check (octet_length(details::text) <= 4000)
);
create index mail_dns_scan_tenant_idx on mail_dns_scan (tenant_id);

-- §6, §7: one row per scan of the customer Accounts report's storage bands and app list, two requests of their own, each
-- with its own report date (each walks back up to 2 days on its own). A null band is unknown.
create table customer_report_scan (
    scan_job_id             uuid    not null primary key,
    tenant_id               uuid    not null references tenant(id) on delete cascade,
    bands_state             text    not null,
    bands_report_date       date,
    bands_unavailable_reason text,
    users_quota_lt50        int     check (users_quota_lt50 >= 0),
    users_quota_50_80       int     check (users_quota_50_80 >= 0),
    users_quota_ge80        int     check (users_quota_ge80 >= 0),
    apps_state              text    not null,
    apps_report_date        date,
    apps_unavailable_reason text,
    apps_truncated          boolean not null default false,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    constraint customer_report_scan_bands_ck check (bands_state in ('READ', 'UNREAD', 'NOT_READABLE')),
    constraint customer_report_scan_apps_ck check (apps_state in ('READ', 'NONE_LISTED', 'UNREADABLE', 'UNREAD', 'NOT_READABLE'))
);
create index customer_report_scan_tenant_idx on customer_report_scan (tenant_id);

-- §7: the third-party apps Google lists, at most 500 per scan, highest user count first (app_rank 0 is the first). The name is
-- Google's, cut to 200 characters, or null when Google gives none; Google's client id is never kept.
create table authorized_app (
    scan_job_id uuid not null,
    app_rank    int  not null check (app_rank >= 0 and app_rank < 500),
    tenant_id   uuid not null references tenant(id) on delete cascade,
    name        text check (char_length(name) <= 200),
    users       int  not null check (users >= 0),
    primary key (scan_job_id, app_rank),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index authorized_app_tenant_idx on authorized_app (tenant_id);

-- §4.1: Google's account warnings ride the admin log in a group of their own. The same list, wider by one; every row the
-- running release writes is in it (ruling 438).
alter table admin_log_event drop constraint admin_log_event_group_ck;
alter table admin_log_event add constraint admin_log_event_group_ck check (event_group in (
    'ACCOUNTS', 'OFFBOARDING', 'ADMIN_ACCESS', 'MAIL_ACCESS', 'SIGN_IN', 'APP_ACCESS', 'LICENSING', 'SETTINGS', 'GOOGLE_FLAGGED'));
