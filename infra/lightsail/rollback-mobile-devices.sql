-- Run BEFORE starting a build older than the mobile device read (spec 2026-11-21, its migration V53), once the read was ever on
-- (MOBILE_DEVICES_ENABLED or a preview customer id), with the app stopped, in one transaction (psql's -1). Safe to run again: a
-- second run changes nothing. Tested as written by RollbackMobileDevicesTest. Turning MOBILE_DEVICES_ENABLED off (and emptying
-- MOBILE_DEVICES_PREVIEW_CUSTOMER_IDS) is the first rollback and needs none of this.
--
-- Why: the older build reads a finding's kind with FindingKind.valueOf, which throws on DEVICE_ON_LEAVER and DEVICE_COMPROMISED,
-- and a session's pending grant mark holds a GrantFeature it has no constant for (DEVICES_READ), so that session would fail to
-- load. The V53 tables stay (expand-only): the older build never reads them. The scope stored on oauth_credential.granted_scopes
-- is harmless (only checked by name). A muted kind (agent_preference) is read with runCatching and skipped.
--
-- 1. The device reviews first, so no proposal keeps a finding id that is gone (a review has no action_evidence).
delete from agent_proposal where kind = 'REVIEW' and split_part(proposal_key, '|', 4) in ('DEVICE_ON_LEAVER', 'DEVICE_COMPROMISED');

-- 2. The device findings.
delete from agent_finding where kind in ('DEVICE_ON_LEAVER', 'DEVICE_COMPROMISED');

-- 3. Pending grant marks that name the device grant (Java serialisation writes an enum constant's name as UTF-8 text). This deletes
-- the session's whole `oauth_grants` attribute, so any other grant pending in that same session goes too: it only drops grants
-- someone has not finished (they start it again). Other sessions stay.
delete from spring_session_attributes
 where attribute_name = 'oauth_grants' and position(convert_to('DEVICES_READ', 'UTF8') in attribute_bytes) > 0;
