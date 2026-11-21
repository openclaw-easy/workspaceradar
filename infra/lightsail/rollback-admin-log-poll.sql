-- Run BEFORE starting a build older than the daily admin-log read (spec 2026-11-21 admin-log poll, its migration V50), once an
-- admin has switched the same-day alert on, with the app stopped, in one transaction (psql's -1). Safe to run again: a second
-- run changes nothing. Tested as written by RollbackAdminLogPollTest.
--
-- Why: the older build reads agent_routine.kind and agent_message.routine_kind with RoutineKind.valueOf, which throws on
-- ADMIN_ALERT (Settings, Home, Activity and the sender's sweep every five minutes). admin_log_poll (today's claim and its stored_*
-- columns) and admin_log_event.alerted_on and .provisional stay (expand-only): the older build never reads them, and the events a
-- daily read stored are ordinary events to it (a provisional row keeps what the daily read stored, as before V50's repair).
-- Turning ADMIN_LOG_POLL_ENABLED off is the first rollback and needs none of this.
--
-- 1. The same-day alerts, sent or waiting.
delete from agent_message where routine_kind = 'ADMIN_ALERT';

-- 2. The routine rows that switched them on.
delete from agent_routine where kind = 'ADMIN_ALERT';
