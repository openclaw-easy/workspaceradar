-- Run BEFORE starting a build older than data transfers (spec 2026-11-21, migration V54), once a transfer was ever approved on
-- this release, with the app stopped, in one transaction (psql's -1). Safe to run again: a second run changes nothing. Tested as
-- written by RollbackDataTransferTest.
--
-- Why: the older build reads a proposal's and an action's kind with ProposalKind.valueOf, which throws on TRANSFER_DATA, so every
-- list of proposals or actions that met one would fail. The rows go; the record of each transfer Google was asked for does not:
-- it is kept first, whole, in rollback_data_transfer_evidence (Rule 8: a change Radar made stays traceable to its approval and to
-- Google's answer). The V54 table and column stay (expand-only): the older build never reads them. Turning DATA_TRANSFER_ENABLED
-- off is the first rollback and needs none of this, but it does not remove the rows.
--
-- 1. Where the kept rows go: one row per original row, as JSON, with the table it came from. Removed with its tenant.
create table if not exists rollback_data_transfer_evidence (
    kept_at    timestamptz not null default now(),
    tenant_id  uuid        not null references tenant(id) on delete cascade,
    source     text        not null,
    row_id     text        not null,
    content    jsonb       not null,
    primary key (source, row_id)
);

-- 2. Every transfer's evidence rows, proposals and transfer rows, kept once.
insert into rollback_data_transfer_evidence (tenant_id, source, row_id, content)
    select a.tenant_id, 'action_evidence', a.id::text, to_jsonb(a) from action_evidence a where a.kind = 'TRANSFER_DATA'
    on conflict (source, row_id) do nothing;
insert into rollback_data_transfer_evidence (tenant_id, source, row_id, content)
    select p.tenant_id, 'agent_proposal', p.id::text, to_jsonb(p) from agent_proposal p where p.kind = 'TRANSFER_DATA'
    on conflict (source, row_id) do nothing;
insert into rollback_data_transfer_evidence (tenant_id, source, row_id, content)
    select d.tenant_id, 'data_transfer', d.proposal_id::text, to_jsonb(d) from data_transfer d
    on conflict (source, row_id) do nothing;

-- 3. The rows the older build cannot read. Their action_evidence and data_transfer rows cascade from the proposal.
delete from action_evidence where kind = 'TRANSFER_DATA';
delete from agent_proposal where kind = 'TRANSFER_DATA';
