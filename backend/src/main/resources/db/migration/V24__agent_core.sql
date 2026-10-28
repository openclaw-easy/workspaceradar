-- The agent (docs/superpowers/specs/2026-10-28-workspace-agent-design.md §8). Expand-only.
-- Numbered V24 (the spec said V25) so it lands before the session tables, which ship later in this branch.

alter table tenant add column time_zone text not null default 'Europe/Berlin';
alter table tenant add column sample_briefing_sent_at timestamptz;
alter table tenant add column names_in_email boolean not null default false;
alter table tenant add column names_in_email_set_by text;
alter table tenant add column names_in_email_set_at timestamptz;

-- What the agent knows (§2.1). One unresolved row per (tenant, finding_key); resolved rows are kept.
create table agent_finding (
    id                      uuid primary key,
    tenant_id               uuid        not null references tenant(id) on delete cascade,
    kind                    text        not null,
    subject_type            text        not null,
    subject_id              uuid,
    sku_id                  text,
    finding_key             text        not null,
    monthly_minor           bigint,
    currency                char(3),
    provenance              text,
    confidence              text        not null,
    details                 jsonb       not null default '{}',
    first_seen_at           timestamptz not null,
    last_seen_at            timestamptz not null,
    first_scan_job_id       uuid        not null,
    last_scan_job_id        uuid        not null,
    resolved_at             timestamptz,
    resolved_by_scan_job_id uuid,
    admin_state             text        not null default 'OPEN',
    snoozed_until           date,
    ignore_reason           text,
    foreign key (tenant_id, subject_id) references seat (tenant_id, id) on delete cascade,
    constraint agent_finding_subject_ck check (subject_type in ('SEAT', 'DOMAIN')),
    constraint agent_finding_state_ck check (admin_state in ('OPEN', 'SNOOZED', 'IGNORED')),
    constraint agent_finding_conf_ck check (confidence in ('HIGH', 'DEGRADED')),
    constraint agent_finding_money_ck check ((monthly_minor is null) = (currency is null))
);
create index agent_finding_tenant_idx on agent_finding (tenant_id);
create unique index agent_finding_open_key_idx on agent_finding (tenant_id, finding_key) where resolved_at is null;
create index agent_finding_subject_idx on agent_finding (tenant_id, subject_id) where subject_id is not null;

-- What the agent wants to do (§2.2). One open row per (tenant, proposal_key).
create table agent_proposal (
    id                uuid primary key,
    tenant_id         uuid        not null references tenant(id) on delete cascade,
    kind              text        not null,
    subject_type      text        not null,
    subject_id        uuid,
    sku_id            text,
    proposal_key      text        not null,
    finding_ids       uuid[]      not null default '{}',
    monthly_minor     bigint,
    currency          char(3),
    provenance        text,
    realisable        text        not null,
    explanation       text        not null,
    review_url        text,
    state             text        not null default 'PROPOSED',
    created_via       text        not null default 'RULES',
    created_at        timestamptz not null default now(),
    expires_at        timestamptz not null,
    decided_at        timestamptz,
    decided_by        text,
    decided_via       text,
    decline_reason    text,
    snoozed_until     date,
    done_declared_at  timestamptz,
    foreign key (tenant_id, subject_id) references seat (tenant_id, id) on delete cascade,
    constraint agent_proposal_state_ck check (state in ('PROPOSED', 'APPROVED', 'EXECUTED', 'FAILED', 'SKIPPED_CHANGED', 'DECLINED', 'EXPIRED')),
    constraint agent_proposal_real_ck check (realisable in ('NOW', 'AT_RENEWAL', 'UNKNOWN_PLAN', 'NONE')),
    constraint agent_proposal_money_ck check ((monthly_minor is null) = (currency is null))
);
create index agent_proposal_tenant_idx on agent_proposal (tenant_id);
create unique index agent_proposal_open_key_idx on agent_proposal (tenant_id, proposal_key) where state in ('PROPOSED', 'APPROVED');

-- What the agent has been told (§2.5). Every row is visible and deletable in Settings.
create table agent_preference (
    id          uuid primary key,
    tenant_id   uuid        not null references tenant(id) on delete cascade,
    kind        text        not null,
    value       text        not null,
    reason      text,
    created_at  timestamptz not null default now(),
    created_by  text,
    created_via text        not null default 'APP',
    constraint agent_preference_kind_ck check (kind in ('IGNORE_SEAT', 'IGNORE_OU', 'IGNORE_KIND')),
    unique (tenant_id, kind, value)
);
create index agent_preference_tenant_idx on agent_preference (tenant_id);

-- A routine per tenant (§2.4). Absent row = default (on for WEEKLY_BRIEFING and CHANGES only once a recipient exists).
create table agent_routine (
    tenant_id     uuid        not null references tenant(id) on delete cascade,
    kind          text        not null,
    enabled       boolean     not null default true,
    recipient     text        not null,
    enabled_at    timestamptz not null default now(),
    enabled_by    text,
    last_period   text,
    last_run_at   timestamptz,
    primary key (tenant_id, kind),
    constraint agent_routine_kind_ck check (kind in ('WEEKLY_BRIEFING', 'RENEWAL_COUNTDOWN', 'CHANGES', 'MONTHLY_SAVINGS_STATEMENT'))
);
create index agent_routine_tenant_idx on agent_routine (tenant_id);

-- The outbox (§2.4). period_key makes one message per (tenant, routine, period) at most.
create table agent_message (
    id                  uuid primary key,
    tenant_id           uuid        not null references tenant(id) on delete cascade,
    routine_kind        text        not null,
    period_key          text        not null,
    scan_job_id         uuid,
    recipient           text        not null,
    message_id          text        not null unique,
    subject             text        not null,
    facts               jsonb       not null,
    rendered_text       text        not null,
    rendered_html       text        not null,
    written_by          text        not null,
    proposal_ids        uuid[]      not null default '{}',
    sample              boolean     not null default false,
    created_at          timestamptz not null default now(),
    last_attempt_at     timestamptz,
    attempts            int         not null default 0,
    sent_at             timestamptz,
    last_error          text,
    provider_message_id text,
    unique (tenant_id, routine_kind, period_key),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index agent_message_tenant_idx on agent_message (tenant_id);
create index agent_message_due_idx on agent_message (created_at) where sent_at is null;

-- The Home lead and the briefing's model-written text, cached per scan by facts hash (mirrors scan_brief).
create table agent_briefing (
    tenant_id       uuid        not null references tenant(id) on delete cascade,
    scan_job_id     uuid        not null,
    facts_hash      text        not null,
    text            jsonb       not null,
    written_by      text        not null,
    model           text,
    prompt_version  text,
    generated_at    timestamptz not null,
    ai_retry_after  timestamptz,
    primary key (tenant_id, scan_job_id),
    foreign key (tenant_id, scan_job_id) references scan_job (tenant_id, id) on delete cascade
);
create index agent_briefing_tenant_idx on agent_briefing (tenant_id);
