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
-- The kept rows include the recipient's address (in the action's recorded calls). They are a rollback record, not part of the
-- product: once the rollback is settled (a release with V54 is back, or the evidence is no longer needed), and at the latest 365
-- days after the newest kept action finished (the action_evidence retention, Rule 8), drop the table: drop table
-- rollback_data_transfer_evidence; (N-5). It also goes with its tenant on a disconnect.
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

-- 3. The rows the older build cannot read: the transfer actions first, then their proposals (data_transfer cascades from those).
delete from action_evidence where kind = 'TRANSFER_DATA';
delete from agent_proposal where kind = 'TRANSFER_DATA';

-- 4. A release held for its seat's transfer (ruling 1093) carries a hold reason the older build's HoldReason.valueOf does not
-- know. The hold goes: the older build judges that release again on its next run, as any approval.
update agent_proposal set hold_reason = null where hold_reason = 'TRANSFER_UNFINISHED';

-- 5. Pending grant marks that name the data transfer grant (DATA_TRANSFER; final review M-4). An older build has no GrantFeature
-- constant for it, so that session's /oauth2/grant and /oauth2/callback would fail to read the attribute until the session ends.
-- Java serialisation writes an enum constant's name as UTF-8 text. This deletes the session's whole `oauth_grants` attribute, so
-- any other grant pending in that same session goes too: it only drops grants someone has not finished (they start it again).
-- Other sessions stay.
delete from spring_session_attributes
 where attribute_name = 'oauth_grants' and position(convert_to('DATA_TRANSFER', 'UTF8') in attribute_bytes) > 0;
