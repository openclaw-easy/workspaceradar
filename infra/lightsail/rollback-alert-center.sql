-- Run BEFORE starting a build older than Google's alerts (alert center spec 2026-11-21, its migration V51), once
-- ALERT_CENTER_ENABLED (or its preview list) was ever on with this release (a scan ran, or an admin started the alert grant), with
-- the app stopped, in one transaction (psql's -1). Safe to run again: a second run changes nothing. Tested as written by
-- RollbackAlertCenterTest.
--
-- Why: the older build reads a briefing's leads into a map keyed by its own BriefingPart, which has no ALERT_CENTER. The alert tables
-- stay (expand-only): the older build never reads them. No finding, proposal or routine kind is added by this release; a grant
-- feature is (ALERT_CENTER), so a session's pending grant mark naming it goes too (2). Turning ALERT_CENTER_ENABLED off (and
-- emptying ALERT_CENTER_PREVIEW_CUSTOMER_IDS) is the first rollback and needs none of this.
--
-- 1. Briefings with an alert center lead (written without the jsonb ? operator, which JDBC reads as a parameter).
delete from agent_briefing where text -> 'leads' -> 'ALERT_CENTER' is not null;

-- 2. Pending grant marks that name the alert grant (ALERT_CENTER; final review M-4). An older build has no GrantFeature
-- constant for it, so that session's /oauth2/grant and /oauth2/callback would fail to read the attribute until the session ends.
-- Java serialisation writes an enum constant's name as UTF-8 text. This deletes the session's whole `oauth_grants` attribute, so
-- any other grant pending in that same session goes too: it only drops grants someone has not finished (they start it again).
-- Other sessions stay.
delete from spring_session_attributes
 where attribute_name = 'oauth_grants' and position(convert_to('ALERT_CENTER', 'UTF8') in attribute_bytes) > 0;
