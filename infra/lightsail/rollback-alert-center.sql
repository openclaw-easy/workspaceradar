-- Run BEFORE starting a build older than Google's alerts (alert center spec 2026-11-21, its migration V51), once a scan has run on
-- this release with ALERT_CENTER_ENABLED (or its preview list) on, with the app stopped, in one transaction (psql's -1). Safe to run
-- again: a second run changes nothing. Tested as written by RollbackAlertCenterTest.
--
-- Why: the older build reads a briefing's leads into a map keyed by its own BriefingPart, which has no ALERT_CENTER. The alert tables
-- stay (expand-only): the older build never reads them. No finding, proposal or routine kind is added by this release. Turning
-- ALERT_CENTER_ENABLED off (and emptying ALERT_CENTER_PREVIEW_CUSTOMER_IDS) is the first rollback and needs none of this.
--
-- Briefings with an alert center lead (written without the jsonb ? operator, which JDBC reads as a parameter).
delete from agent_briefing where text -> 'leads' -> 'ALERT_CENTER' is not null;
