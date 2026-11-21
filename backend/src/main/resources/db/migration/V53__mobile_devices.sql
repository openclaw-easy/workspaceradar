-- Mobile devices spec (2026-11-21) §4. Expand-only: two new tables. Disconnect removes them with the tenant; each follows its
-- scan (retention prunes scan_job, a failed scan's rows are cleared). No device identifier, no address, no name and no Google
-- message is ever stored here (rulings 1003, 1004, 1010): per device, the seat it matched, its kind, model, OS and states.

-- One row per scan whose device read ran (the gate on). status: READ (every page), PARTIAL (stopped after a page: "at least"),
-- NOT_GRANTED (the scope was not on the scan's token: no request), REFUSED (Google said no), FAILED (could not read, or the stage
-- threw). reason: a code only. unmatched_devices: devices whose addresses matched no seat, counted, never kept (ruling 1005).
create table mobile_device_scan (
    scan_job_id        uuid        not null primary key,
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    status             text        not null,
    reason             text,
    read_at            timestamptz not null,
    devices_seen       int         not null default 0,
    pages              int         not null default 0,
    unmatched_devices  int         not null default 0,
    constraint mobile_device_scan_status_ck check (status in ('READ', 'PARTIAL', 'NOT_GRANTED', 'REFUSED', 'FAILED')),
    constraint mobile_device_scan_reason_ck check (reason is null or char_length(reason) <= 120),
    constraint mobile_device_scan_counts_ck check (devices_seen >= 0 and pages >= 0 and unmatched_devices >= 0),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index mobile_device_scan_tenant_idx on mobile_device_scan (tenant_id);

-- One row per device and the seat it matched. account_state: the seat's state in the roster the scan read. model, os: as the device
-- reports them, at most 80 characters (ruling 1026). last_sync_at: null when Google sent none it could read.
create table mobile_device_seen (
    tenant_id      uuid        not null references tenant(id) on delete cascade,
    scan_job_id    uuid        not null,
    seat_id        uuid        not null,
    account_state  text        not null,
    device_type    text        not null,
    model          text,
    os             text,
    status         text        not null,
    last_sync_at   timestamptz,
    compromised    text        not null,
    encryption     text        not null,
    constraint mobile_device_seen_state_ck check (account_state in ('ACTIVE', 'SUSPENDED', 'ARCHIVED')),
    constraint mobile_device_seen_type_ck check (device_type in ('ANDROID', 'IOS', 'GOOGLE_SYNC', 'WINDOWS', 'OTHER')),
    constraint mobile_device_seen_status_ck check (status in ('APPROVED', 'PENDING', 'BLOCKED', 'WIPING', 'WIPED', 'UNPROVISIONED', 'UNKNOWN')),
    constraint mobile_device_seen_compromised_ck check (compromised in ('COMPROMISED', 'NOT_COMPROMISED', 'UNKNOWN')),
    constraint mobile_device_seen_encryption_ck check (encryption in ('ENCRYPTED', 'NOT_ENCRYPTED', 'UNSUPPORTED', 'UNKNOWN')),
    constraint mobile_device_seen_text_ck check (
        (model is null or char_length(model) between 1 and 80) and (os is null or char_length(os) between 1 and 80)
    ),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index mobile_device_seen_scan_idx on mobile_device_seen (tenant_id, scan_job_id, seat_id);
