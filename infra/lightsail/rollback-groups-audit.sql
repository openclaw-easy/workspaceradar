-- Run BEFORE starting a build older than the groups audit (spec 2026-11-21, its migration V52), once GROUPS_AUDIT_ENABLED (or its
-- preview list) was ever on with this release (a scan ran, or an admin started the groups grant), with the app stopped, in one
-- transaction (psql's -1). Safe to run again: a second run changes nothing. Tested as written by RollbackGroupsAuditTest.
--
-- Why: the older build reads a finding's kind with FindingKind.valueOf, which throws on the three groups kinds. The groups tables
-- stay (expand-only): the older build never reads them. Turning GROUPS_AUDIT_ENABLED off (and emptying its preview list) is the
-- first rollback and needs none of this. The granted scopes stay on the stored credential; the older build never asks for them. A
-- session's pending grant mark naming GROUPS_READ is a constant the older build does not have, so it goes (3).
--
-- 1. The groups reviews first, so no proposal keeps a finding id that is gone (action_evidence cascades; a review has none).
delete from agent_proposal where kind = 'REVIEW'
    and split_part(proposal_key, '|', 4) in ('GROUP_OPEN_TO_INTERNET', 'GROUP_OUTSIDE_MEMBERS', 'GROUP_OWNED_BY_LEAVERS');

-- 2. The groups findings.
delete from agent_finding where kind in ('GROUP_OPEN_TO_INTERNET', 'GROUP_OUTSIDE_MEMBERS', 'GROUP_OWNED_BY_LEAVERS');

-- 3. Pending grant marks that name the groups grant (GROUPS_READ; final review M-4). An older build has no GrantFeature
-- constant for it, so that session's /oauth2/grant and /oauth2/callback would fail to read the attribute until the session ends.
-- Java serialisation writes an enum constant's name as UTF-8 text. This deletes the session's whole `oauth_grants` attribute, so
-- any other grant pending in that same session goes too: it only drops grants someone has not finished (they start it again).
-- Other sessions stay.
delete from spring_session_attributes
 where attribute_name = 'oauth_grants' and position(convert_to('GROUPS_READ', 'UTF8') in attribute_bytes) > 0;
