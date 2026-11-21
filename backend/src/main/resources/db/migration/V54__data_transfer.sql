-- Data transfer spec (2026-11-21) §5. Expand-only: one new table and one new column on action_evidence. Nothing here is read
-- by an older build: rolled back past V54, a TRANSFER_DATA proposal an older build meets is a kind it does not know, which its
-- executor cannot claim (spec §5.3, ruling 1076: infra/lightsail/rollback-data-transfer.sql ends them first).

-- One row per transfer the admin approved (a TRANSFER_DATA proposal): who the files go to, whether the calendar goes too, and
-- what Google last said. The leaver is the proposal's subject; both seats are this tenant's. No file, folder, event or calendar
-- name is ever kept: Google's answers name the two users by their Google ids, the applications by id and the statuses.
-- status: the status Radar shows (DataTransferRules.TransferStatus). google_status, drive_status, calendar_status: Google's
-- own codes, verbatim and short. status_response: Google's last transfers.get answer, verbatim (Rule 9: the status shown is
-- traceable to it). next_check_at null: no further status read (final, or past 14 days).
create table data_transfer (
    tenant_id            uuid        not null references tenant(id) on delete cascade,
    proposal_id          uuid        not null,
    source_seat_id       uuid        not null,
    recipient_seat_id    uuid        not null,
    include_calendar     boolean     not null,
    status               text        not null default 'WAITING',
    action_id            uuid,
    google_transfer_id   text,
    google_status        text,
    drive_status         text,
    calendar_status      text,
    status_response      jsonb,
    requested_at         timestamptz,
    checked_at           timestamptz,
    next_check_at        timestamptz,
    finished_at          timestamptz,
    created_at           timestamptz not null default now(),
    primary key (tenant_id, proposal_id),
    foreign key (tenant_id, proposal_id) references agent_proposal (tenant_id, id) on delete cascade,
    foreign key (tenant_id, source_seat_id) references seat (tenant_id, id) on delete cascade,
    foreign key (tenant_id, recipient_seat_id) references seat (tenant_id, id) on delete cascade,
    constraint data_transfer_status_ck check (status in ('WAITING', 'REQUESTED', 'IN_PROGRESS', 'COMPLETED', 'FAILED', 'NOT_SENT', 'REFUSED', 'NOT_LISTED', 'UNCONFIRMED', 'UNRECOGNISED', 'UNRESOLVED')),
    constraint data_transfer_parties_ck check (source_seat_id <> recipient_seat_id),
    constraint data_transfer_codes_ck check (
        (google_transfer_id is null or char_length(google_transfer_id) <= 200)
        and (google_status is null or char_length(google_status) <= 60)
        and (drive_status is null or char_length(drive_status) <= 60)
        and (calendar_status is null or char_length(calendar_status) <= 60)
    )
);
create index data_transfer_source_idx on data_transfer (tenant_id, source_seat_id);
create index data_transfer_due_idx on data_transfer (next_check_at) where next_check_at is not null;

-- The calls a data transfer makes beyond the three slots a licence write fills (identity, precheck, write): the recipient's
-- Directory read and the applications list, each verbatim as {endpoint, verb, request, status, response} (Rule 8). Null on
-- every other action.
alter table action_evidence add column more_calls jsonb;
