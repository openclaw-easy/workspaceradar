-- Run BEFORE starting a build older than Drive sharing (spec 2026-11-21, its migration V48, written as V47 and renumbered
-- at merge after scheduled actions), once a scan has run on this release, with the app stopped, in one transaction (psql's -1). Safe to run again: a
-- second run changes nothing. Tested as written by RollbackDriveSharingTest.
--
-- Why: the older build reads a finding's kind with FindingKind.valueOf, which throws on DRIVE_FILES_PUBLIC, and a briefing's
-- leads into a map keyed by its own BriefingPart, which has no DRIVE_SHARING. The Drive tables stay (expand-only): the older build never reads them. Turning
-- DRIVE_SHARING_ENABLED off is the first rollback and needs none of this.
--
-- 1. The Drive reviews first, so no proposal keeps a finding id that is gone (action_evidence cascades; a review has none).
delete from agent_proposal where kind = 'REVIEW' and split_part(proposal_key, '|', 4) = 'DRIVE_FILES_PUBLIC';

-- 2. The Drive findings.
delete from agent_finding where kind = 'DRIVE_FILES_PUBLIC';

-- 3. Briefings with a Drive sharing lead (written without the jsonb ? operator, which JDBC reads as a parameter).
delete from agent_briefing where text -> 'leads' -> 'DRIVE_SHARING' is not null;
