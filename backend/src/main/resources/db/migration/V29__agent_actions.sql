-- Agent step 2 (docs/superpowers/specs/2026-10-28-workspace-agent-design.md §2.3, §4.3). Expand-only.

-- Why an APPROVED proposal has not run yet (ActionRules). Null: nothing is holding it.
alter table agent_proposal add column hold_reason text;
alter table agent_proposal add column undo_of_action_id uuid;

-- One row per attempt to act on an approval: the claim (RUNNING), then the precondition read and
-- the write, verbatim, with Google's status and body (Rule 8: every change traces to its approval
-- and to Google's response). Kept 365 days (RetentionScheduler).
create table action_evidence (
    id                 uuid primary key,
    tenant_id          uuid        not null references tenant(id) on delete cascade,
    proposal_id        uuid        not null,
    kind               text        not null,
    subject_id         uuid,
    sku_id             text,
    product_id         text,
    precheck_endpoint  text,
    precheck_verb      text,
    precheck_request   jsonb,
    precheck_status    int,
    precheck_response  jsonb,
    write_endpoint     text,
    write_verb         text,
    write_request      jsonb,
    write_status       int,
    write_response     jsonb,
    outcome            text        not null default 'RUNNING',
    reason             text,
    approved_by        text,
    approved_at        timestamptz,
    undo_of_action_id  uuid,
    started_at         timestamptz not null,
    finished_at        timestamptz,
    foreign key (tenant_id, proposal_id) references agent_proposal (tenant_id, id) on delete cascade,
    foreign key (tenant_id, subject_id) references seat (tenant_id, id) on delete cascade,
    constraint action_evidence_outcome_ck check (outcome in ('RUNNING', 'DONE', 'FAILED', 'UNKNOWN_OUTCOME', 'SKIPPED_CHANGED')),
    constraint action_evidence_precheck_verb_ck check (precheck_verb is null or precheck_verb = 'GET'),
    constraint action_evidence_write_verb_ck check (write_verb is null or write_verb in ('DELETE', 'POST', 'PUT'))
);
create index action_evidence_tenant_idx on action_evidence (tenant_id);
create index action_evidence_proposal_idx on action_evidence (tenant_id, proposal_id);
create index action_evidence_subject_idx on action_evidence (tenant_id, subject_id) where subject_id is not null;
create index action_evidence_started_idx on action_evidence (tenant_id, started_at desc);
-- One claim at a time per proposal: the second runner finds this and does nothing.
create unique index action_evidence_running_idx on action_evidence (tenant_id, proposal_id) where outcome = 'RUNNING';
