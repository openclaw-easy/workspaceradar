-- Alert center spec (2026-11-21) §4. Expand-only: two new tables. Disconnect removes them with the tenant; each follows its scan
-- (retention prunes scan_job, a failed scan's rows are cleared). No alert's data, no address and no Google message is ever stored
-- here (ruling 908): per alert, Google's id, its type and source, when it was created, its status and severity; per scan, the read's state.

-- One row per scan whose alert read ran. read_state: READ, PARTIAL (cut short: every count "at least"), UNREAD (not granted, a
-- failure, or the stage threw), NOT_READABLE (400/404 on the first page), REFUSED (403 on the first page).
-- reason: a code only (NOT_GRANTED, API_DISABLED, PAGE_CAP, ALERT_CENTER_STAGE_ERROR, ...); refused: HTTP_{status}[:{reason}].
create table alert_center_scan (
    scan_job_id      uuid        not null primary key,
    tenant_id        uuid        not null references tenant(id) on delete cascade,
    read_state       text        not null,
    reason           text,
    refused          text,
    window_start     timestamptz not null,
    window_end       timestamptz not null,
    pages            int         not null default 0,
    alerts_seen      int         not null default 0,
    deleted_skipped  int         not null default 0,
    constraint alert_center_scan_state_ck check (read_state in ('READ', 'PARTIAL', 'UNREAD', 'NOT_READABLE', 'REFUSED')),
    constraint alert_center_scan_reason_ck check (reason is null or reason ~ '^[A-Za-z0-9_:]{1,120}$'),
    constraint alert_center_scan_refused_ck check (refused is null or refused ~ '^[A-Za-z0-9_:]{1,120}$'),
    constraint alert_center_scan_window_ck check (window_start <= window_end),
    constraint alert_center_scan_counts_ck check (pages >= 0 and alerts_seen >= 0 and deleted_skipped >= 0),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index alert_center_scan_tenant_idx on alert_center_scan (tenant_id);

-- One row per alert the read saw, at most 500 a scan (5 pages of 100). alert_id: Google's opaque id (ruling 909), kept to tell a
-- new alert from one an earlier read already saw (ruling 925). type, source: Google's names, at most 100 characters, any address
-- masked. created_at: Google's createTime. status, severity: only Google's documented values, else null ("not given").
create table alert_center_alert (
    tenant_id    uuid        not null references tenant(id) on delete cascade,
    scan_job_id  uuid        not null,
    alert_id     text        not null,
    type         text        not null,
    source       text        not null,
    created_at   timestamptz not null,
    status       text,
    severity     text,
    constraint alert_center_alert_key unique (tenant_id, scan_job_id, alert_id),
    constraint alert_center_alert_id_ck check (alert_id ~ '^[A-Za-z0-9._-]{1,128}$'),
    constraint alert_center_alert_text_ck check (char_length(type) between 1 and 100 and char_length(source) between 1 and 100),
    constraint alert_center_alert_status_ck check (status is null or status in ('NOT_STARTED', 'IN_PROGRESS', 'CLOSED')),
    constraint alert_center_alert_severity_ck check (severity is null or severity in ('HIGH', 'MEDIUM', 'LOW')),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
-- No separate index: the unique key starts with (tenant_id, scan_job_id), which every read and delete uses.
