# A daily light read of the admin log between weekly scans (2026-11-21)

Research item #24 of `reports/Competitor feature gap analysis.md`, deferred by the admin-log spec of 2026-11-19 ("Decided
against": "The daily light poll (#24) ... each later, in its own spec"). Design decisions are the owner's delegation; the bar
is robustness and correctness. Branch `admin-poll-2026-11`. Rulings 850 to 899 in
`docs/decisions/2026-11-21-admin-log-poll-rulings.md`. Nothing deploys without the owner.

**No new OAuth scope, no consent-screen change, no Google write, no new paid service.** The read is the scan's own
`getAdminLogEvents` (`admin` and `login` logs, the 52 names of `google/AdminLogEvents.kt`) under the held and verified
`admin.reports.audit.readonly`, over a short window. No Directory, Licensing or usage request. SES only through
`AgentMessageSender`. Behind `ADMIN_LOG_POLL_ENABLED` (`licencereclaim.admin-log-poll.enabled`, default `false`); off, nothing
in this document runs, no request is made, no email is queued and every API answer is byte-identical to the build before.

## 1. Why

Google's admin and login logs are near real time (minutes). Today Radar reads them only during a scan, weekly or on a Rescan,
so a new super admin, a mailbox export or a hijacked account can wait up to a week to reach Security, Home or an email. A daily
read of the same names closes that to a day.

## 2. The read

### 2.1 Who and when

A tenant is read once per day of its own time zone, at or after **07:00 local** (`RoutineClock.SEND_FROM`, the hour every
routine waits for), when all of these hold:

- the flag is on;
- the tenant is connected (an `oauth_credential` row) and its granted scopes include `admin.reports.audit.readonly`;
- weekly monitoring is on for it and an admin opened the app in the last 90 days (the monitoring sweep's own conditions,
  `TenantRepository.dueForMonitoring`): a paused tenant is not read;
- it is paid (`Entitlement.isPaid`): weekly rescans are paid, and this read only serves what they feed;
- its latest finished scan started less than 14 days ago (`RoutineScheduler.STALE_AFTER`), and its latest scan of any outcome
  did not fail with `AUTH_FAILED` (a revoked grant);
- no scan is in flight (`QUEUED` or `ROSTER_READY`).

`AdminLogPoller` (`scan` package) sweeps every 15 minutes and reads at most 20 tenants a sweep. The day is **claimed before any request**
(`admin_log_poll.poll_date`, an atomic conditional upsert), so two instances, a retry or a crash never make a second call set
that day. A read that fails waits for the next day; the weekly scan re-reads the whole window anyway (admin-log §1.2).

### 2.2 Window

Every name from the **base scan's start minus one hour** (base = the latest finished scan at the claim; the hour is
`AdminLogNews.LAG`) to now, no `endTime`. Starting at the scan's start, not its admin-log read, lets the address guard (§2.4)
see every rename or deletion since the roster was read. One request per name per page, as the scan's read; on a quiet domain
52 requests a day.

### 2.3 Storage, and the exclusion with scans

- `admin_log_poll` (V50), one row per tenant, the latest read: `poll_date`, `base_scan_job_id`, `fetched`,
  `unavailable_reason`, `read_from`, `window_end`, `read_events`, `unread_events`, `not_readable_events`. Cascades with the
  tenant and with its base scan.
- Events go into `admin_log_event` **insert-only** (`on conflict do nothing`): a poll never changes a row a scan stored.
  `first_scan_job_id` is the base scan (the column needs one, and its cascade is unchanged), `first_seen_at` the poll's read time.
- The save runs in one transaction **under the tenant's advisory lock** (`ScanJobRepository.lockTenant`, the lock scan creation
  takes), and only when no scan is in flight and the base scan is still the latest finished. Otherwise the read is discarded
  (`SCAN_IN_FLIGHT`, `SCAN_FINISHED_MEANWHILE`): the scan reads it all. So every scan that stores the same events later has a
  read end after the poll's `first_seen_at`.
- Each response is recorded in `scan_evidence` under the base scan as `daily check activities.list {log} {name}`, after the
  scan's own redaction, kept 30 days like every evidence row. The Security evidence link of the scan's rows never shows them.

### 2.4 Who and whom

The scan's matcher, against **the base scan's roster only** (`seat.last_seen_at ≥` its start), and only when `RENAME_USER`,
`DELETE_USER` and `UNDELETE_USER` were all read and none happened in the window. Otherwise no address is matched: actors
`UNKNOWN`, targets `UNMATCHED`, and the next scan's upsert fills the seats. A poll's match is never corrected later (the scan
only fills a null), so it never guesses: a rename, a deletion or an account created since the roster could put an address on
the wrong seat.

## 3. Exactly once: the weekly is unchanged (the key risk)

- **A poll is never an earlier read.** "New on S" (ruling 199) measures against finished scans' `admin_log_scan` rows only
  (`AdminLogRepository.earlierReads`); the poll writes none. So P, the latest finished scan that read a name before S, is a scan.
- **An event the poll stores first** has `first_seen_at` = T with P.end < T ≤ S.end (§2.3's lock). It is new on S, the next
  finished scan that reads its name, exactly once: it occurred after P.end, or in the hour before with T after P.end. If S
  cannot read the name, the scan after it reports it (P is still the earlier scan).
- **The base scan's own news never moves.** An event the poll stores in the hour before the base scan's read is in that scan's
  view (a true fact on its timeline and checklist), but `first_seen_at` after its read keeps it out of its news (ruling 245).
- **Nothing is marked "already emailed".** The weekly briefing, the `CHANGES` email, the `ADMIN_LOG` and `FLAGGED` parts and
  Home's scan lines count every event once, on S, whether or not a same-day alert named it. The weekly is the record; an alert
  is a heads-up that may have bounced or been off.
- **Findings dates and the leaver checklist** read the scan's view at its hook, as before.

`AdminLogPollExactlyOnceTest` pins each of these through the database.

## 4. What the admin sees

### 4.1 Security

On the **latest finished scan only**, and only while the latest poll's base is that scan, "Admin changes" and "Flagged by
Google" each open with **"Since this scan"**: the events of names the poll read, after the scan's read and up to the poll's,
in the sections' own sentences, newest first. Caption: "From Radar's daily check of Google's logs on {day} at {HH:mm}. The next
scan adds these to the list below." When a name was unread: "Part of the log could not be read on the daily check, so changes
of those kinds may be missing." An unmatched target reads "an account Radar matches at the next scan". No evidence link. An
older scan's sections are unchanged. The API adds `sinceScan` to `AdminLogDto` and `GoogleFlaggedDto`, absent (not null) when
there is none.

### 4.2 Home

`HomeDto.dailyCheckLine` (absent when none), under "What changed", with "See admin changes":

> Since the scan on {D}, Radar's daily check found in Google's admin log: {bits}. Google flagged in its sign-in log: {bits}.

Each sentence only when it has bits; the bits are the briefing's own (`BriefingTemplate.adminLogBits`, `flaggedBits`), counted
by the briefing's rules (automated admin events are not counted; Google's warnings are). Then, when a name was unread, "Part of
the log could not be read on the daily check." None when there is nothing to say.

### 4.3 The same-day alert (opt-in, default off)

A routine, `ADMIN_ALERT`, "Same-day security alerts", in Settings beside the others: off until the admin switches it on, paid,
addressed to the signed-in admin as every routine, switched off by the one-click unsubscribe with the rest, checked again at
send time (on, same recipient), and offered only with the flag and the agent on.

**High-risk, a fixed list** (`AdminLogAlerts`):

| Bit | Events |
|---|---|
| "{n} {account/accounts} given admin rights" | `GRANT_ADMIN_PRIVILEGE`, `GRANT_DELEGATED_ADMIN_PRIVILEGES`, `ASSIGN_ROLE`; distinct targets |
| "2-step verification turned off for {n} admin {account/accounts}" | `TURN_OFF_2_STEP_VERIFICATION` on a seat the Directory lists as admin, or one given admin rights in the same alert |
| "{n} email {monitor/monitors} set up" | `CREATE_EMAIL_MONITOR` |
| "{n} mailbox {export/exports} requested" | `REQUEST_MAILBOX_DUMP` |
| "domain-wide access given to {n} API {client/clients}" | `AUTHORIZE_API_CLIENT_ACCESS`; distinct clients |
| "{n} {account/accounts} disabled by Google as hijacked" | `account_disabled_hijacked` |
| "{n} {account/accounts} disabled by Google after a password leak" | `account_disabled_password_leak` |
| "a possible government-backed attack on {n} {account/accounts}" | `gov_attack_warning` |

Admin-log events by an automated caller are not alerted (ruling 231's counting); Google's warnings always are.

**Candidates:** high-risk events stored for the tenant, by a scan or a poll, that occurred in the 48 hours up to the check and
were never in an alert (`admin_log_event.alerted_on` null). At most one alert per tenant per local day: `agent_message`'s
unique (tenant, `ADMIN_ALERT`, `{date}`); the events it counts get `alerted_on` in the same transaction as the enqueue.

**Text, template only** (no model; counts only, no address, name or app name, as the briefing's admin-log part):

- Subject: "Same-day alert for {domain}: {first bit}" (one bit), or "Same-day alert for {domain}: {n} high-risk changes".
- "High-risk changes on {domain}" (heading), then "At Radar's daily check on {long date}, Google's logs show: {bits}." then
  "If you did not expect this, check it now. Security in the app has the details." (link "Open Security"), then "The Admin
  console's alert center and the account's page have Google's details." Why-line: "You're getting this because same-day security
  alerts are on for {domain}. Radar sends at most one a day." Then the usual promise, Settings and "Stop these emails" links.

The sender drops an alert still waiting after 24 hours (`ALERT_TOO_OLD`) or when the flag is off at send time
(`ADMIN_ALERTS_OFF`), and never renders one again from facts.

## 5. Migration V50, and rolling back past it

```
create table admin_log_poll (...)                               -- §2.3
alter table admin_log_event add column alerted_on date;
agent_routine_kind_ck gains 'ADMIN_ALERT'
```

Expand-only. An older build reads `agent_routine.kind` and `agent_message.routine_kind` with `RoutineKind.valueOf`, which throws on
`ADMIN_ALERT` (Settings, Home, Activity, the sender's sweep). Before starting it, with the app stopped:
`infra/lightsail/rollback-admin-log-poll.sql` (tested by `RollbackAdminLogPollTest`) deletes those routine rows and messages.
Poll-stored events are ordinary events to it; `admin_log_poll` and `alerted_on` are never read by it. Turning the flag off is the
first rollback and needs no SQL.

## 6. Testing

Unit and integration tests pin: the claim (once a day, across a crash), every skip condition, one tenant's failure not stopping
the next, the lock and discard, insert-only storage, the address guard, the window, the flag-off parity (no request, no row, no
email, no new JSON key, no routine offered), §3's exactly-once cases, the alert's list, candidates, once-a-day and once-per-event,
its text, the sender's drops, and the rollback file. The e2e harness gains step 17 (`docs/E2E.md`): a stubbed daily read with
high-risk events, the alert on and off, the next scan's briefing, and the flag off (`E2E_ADMIN_LOG_POLL=false`). Email is
captured there, never sent.

**Checked live before the flag goes on** (the owner's): that a short `startTime` is accepted for each name (the reference says
any RFC 3339 time); one day's read on the owner's tenant with Demo User given and removed an admin role, and the alert in the
owner's inbox; that the 52 requests a day stay far inside the Reports API quota in the Cloud console.

## Decided against

- **Push notifications** (`activities.watch`): a public webhook, channel renewals and a new failure mode, for minutes instead of
  hours.
- **More than one read a day**, or a retry the same day: the cost doubles for a few hours.
- **Naming the account in the alert**, or model wording.
- **A finding or proposal from the poll**: findings stay the scan's (admin-log "Decided against").
- **Marking poll-seen events "already emailed" in the weekly** (§3).
- **Ask Radar from the poll**: it answers from a scan, which says its date.

## Fix wave (final review, 2026-11-21; rulings 879 to 894)

- **The read's time** is the tenant's own, after the claim (ruling 879); `store` discards a read not after the base scan's own.
- **`admin_log_poll`** keeps today's claim and the last stored read apart (ruling 880); a failed or empty day keeps the day before,
  and Security says the latest check did not finish. V50 changed in place (not deployed).
- **Provisional rows** (`admin_log_event.provisional`, ruling 881): what the daily read could not match is replaced by the next
  scan's read once. The address guard covers only the addresses a rename, deletion or undeletion touched (ruling 882).
- **Its own thread and a 90-second budget** per tenant, 2 attempts (ruling 883).
- **`WEEKLY_RESCANS_OFF` and `AUDIT_SCOPE_MISSING`** make the alert unavailable (ruling 884).
- Minors: rulings 885 to 893. Legal pages (privacy §3–§4, DPA Annex 1, support) name the daily read and the alert, 2026-11-21.
