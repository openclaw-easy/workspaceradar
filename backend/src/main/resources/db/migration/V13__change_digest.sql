-- Change digest email (docs/superpowers/specs/2026-09-28-change-digest-email-design.md).
-- Off by default: digest_recipient is null until an admin switches it on, and then holds that
-- admin's own address, not the installer's.
alter table tenant add column digest_recipient text;
alter table tenant add column digest_opted_in_at timestamptz;

-- One queued email per scheduled scan at most (unique scan_job_id). Deleted with its scan by
-- retention and with its tenant by disconnect, through the tenant-scoped foreign key (V9 rule).
create table digest_outbox (
    id                  uuid primary key,
    tenant_id           uuid        not null references tenant(id) on delete cascade,
    scan_job_id         uuid        not null unique,
    recipient           text        not null,
    facts               jsonb       not null,
    created_at          timestamptz not null default now(),
    last_attempt_at     timestamptz,
    attempts            int         not null default 0,
    sent_at             timestamptz,
    last_error          text,
    provider_message_id text,
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index digest_outbox_tenant_idx on digest_outbox (tenant_id);
create index digest_outbox_due_idx on digest_outbox (created_at) where sent_at is null;
