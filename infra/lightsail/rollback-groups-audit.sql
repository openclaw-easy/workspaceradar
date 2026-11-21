-- Run BEFORE starting a build older than the groups audit (spec 2026-11-21, its migration V52), once a scan has run on this
-- release with GROUPS_AUDIT_ENABLED (or its preview list) on, with the app stopped, in one transaction (psql's -1). Safe to run
-- again: a second run changes nothing. Tested as written by RollbackGroupsAuditTest.
--
-- Why: the older build reads a finding's kind with FindingKind.valueOf, which throws on the three groups kinds. The groups tables
-- stay (expand-only): the older build never reads them. Turning GROUPS_AUDIT_ENABLED off (and emptying its preview list) is the
-- first rollback and needs none of this. The granted scopes stay on the stored credential; the older build never asks for them.
--
-- 1. The groups reviews first, so no proposal keeps a finding id that is gone (action_evidence cascades; a review has none).
delete from agent_proposal where kind = 'REVIEW'
    and split_part(proposal_key, '|', 4) in ('GROUP_OPEN_TO_INTERNET', 'GROUP_OUTSIDE_MEMBERS', 'GROUP_OWNED_BY_LEAVERS');

-- 2. The groups findings.
delete from agent_finding where kind in ('GROUP_OPEN_TO_INTERNET', 'GROUP_OUTSIDE_MEMBERS', 'GROUP_OWNED_BY_LEAVERS');
