-- Drive sharing spec (2026-11-21) §4.4. Expand-only: two new tables. Disconnect removes them with the tenant; each follows its
-- scan (retention prunes scan_job, a failed scan's rows are cleared). No file title, file id or shared drive name is ever stored
-- here (§4.1): per-owner counts, outside domains, dates, and Google's event keys for one hour of one scan.

-- One row per scan whose Drive read ran, as admin_log_scan. fetched false: refused, unread as a whole, or the stage threw.
-- unavailable_reason: codes only (PERMISSION_DENIED, REFUSED:HTTP_403:{reason}, DRIVE_SHARING_STAGE_ERROR, ...).
-- coverage: {skuId: LOGGED|SILENT|NO_SIGNAL|UNREAD}. news: tenant-wide counts new on this scan (DriveNews), counts only.
-- boundary_keys: Google's event keys of the counted events in the window's last hour, emptied after 30 days.
-- uncovered_seats: accounts on the roster whose files no coverage entry speaks for (no licence, or a SKU past the 40 kept): never
-- "none" for them.
create table drive_sharing_scan (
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
    outside_owner_events int         not null default 0,
    coverage             jsonb       not null default '{}',
    news                 jsonb       not null default '{}',
    boundary_keys        text[]      not null default '{}',
    boundary_complete    boolean     not null default true,
    uncovered_seats      int         not null default 0,
    constraint drive_sharing_scan_reason_ck check (unavailable_reason is null or char_length(unavailable_reason) <= 120),
    constraint drive_sharing_scan_window_ck check (window_start <= window_end),
    constraint drive_sharing_scan_events_seen_ck check (events_seen >= 0),
    constraint drive_sharing_scan_outside_owner_ck check (outside_owner_events >= 0),
    constraint drive_sharing_scan_uncovered_ck check (uncovered_seats >= 0),
    constraint drive_sharing_scan_coverage_size_ck check (octet_length(coverage::text) <= 2000),
    constraint drive_sharing_scan_news_size_ck check (octet_length(news::text) <= 1000),
    constraint drive_sharing_scan_boundary_ck check (cardinality(boundary_keys) <= 1000),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index drive_sharing_scan_tenant_idx on drive_sharing_scan (tenant_id);

-- One row per owner with anything counted on the scan. SEAT: the file owner's seat. SHARED_DRIVE: shared drive items, keyed
-- by the seat that changed the sharing, null when that was no seat. UNMATCHED: one row for own-domain owners no seat matches.
-- outside_file_domains: the domains files were shared with (OUTSIDE); member_domains: the domains of outside people added to
-- shared drives (MEMBER_OUTSIDE). Each sorted, at most 10 (more_*_domains counts the rest), each at most 253 characters;
-- never an outside address.
-- open_files: distinct files open to anyone (public, published or link) not seen restricted again: what DRIVE_FILES_PUBLIC
-- tests (the per-kind columns count a file once per kind, so their sum less restricted_again can overcount).
-- open_via_folder, open_folders: via_folder and folders over the files open to anyone only, for the review's folder clause.
-- first_at, last_at: the earliest and latest counted event of the row, restrictions included (Security's dates).
-- open_first_at, open_last_at: the earliest and latest open-to-anyone event (public, published or link), what the finding and its
-- review are dated by; null when the row has none.
create table drive_sharing_owner (
    tenant_id        uuid        not null references tenant(id) on delete cascade,
    scan_job_id      uuid        not null,
    owner_kind       text        not null,
    seat_id          uuid,
    public_files     int         not null default 0,
    link_files       int         not null default 0,
    published_files  int         not null default 0,
    outside_files    int         not null default 0,
    via_folder       int         not null default 0,
    folders          int         not null default 0,
    restricted_again int         not null default 0,
    outside_members  int         not null default 0,
    open_files       int         not null default 0,
    open_via_folder  int         not null default 0,
    open_folders     int         not null default 0,
    outside_file_domains text[]  not null default '{}',
    more_file_domains    int     not null default 0,
    member_domains       text[]  not null default '{}',
    more_member_domains  int     not null default 0,
    first_at         timestamptz not null,
    last_at          timestamptz not null,
    open_first_at    timestamptz,
    open_last_at     timestamptz,
    constraint drive_sharing_owner_key unique nulls not distinct (tenant_id, scan_job_id, owner_kind, seat_id),
    constraint drive_sharing_owner_kind_ck check (owner_kind in ('SEAT', 'SHARED_DRIVE', 'UNMATCHED')),
    constraint drive_sharing_owner_seat_ck check ((owner_kind = 'SEAT') = (seat_id is not null) or owner_kind = 'SHARED_DRIVE'),
    constraint drive_sharing_owner_counts_ck check (
        public_files >= 0 and link_files >= 0 and published_files >= 0 and outside_files >= 0 and via_folder >= 0
        and folders >= 0 and restricted_again >= 0 and outside_members >= 0 and more_file_domains >= 0 and more_member_domains >= 0 and open_files >= 0 and open_via_folder >= 0 and open_folders >= 0
    ),
    constraint drive_sharing_owner_domains_ck check (cardinality(outside_file_domains) <= 10 and cardinality(member_domains) <= 10),
    -- No element longer than 253 characters: a check cannot unnest, and no domain holds a '|'.
    constraint drive_sharing_owner_domain_length_ck check (
        array_to_string(outside_file_domains, '|') !~ '[^|]{254}' and array_to_string(member_domains, '|') !~ '[^|]{254}'
    ),
    constraint drive_sharing_owner_dates_ck check (first_at <= last_at),
    constraint drive_sharing_owner_open_dates_ck check (
        (open_first_at is null) = (open_last_at is null) and (open_first_at is null or open_first_at <= open_last_at)
    ),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade,
    foreign key (tenant_id, seat_id) references seat (tenant_id, id) on delete cascade
);
create index drive_sharing_owner_scan_idx on drive_sharing_owner (tenant_id, scan_job_id);
