# Admin changes this week, the leaver checklist, and Archived User as the alternative to release (2026-11-19)

Owner's request, 2026-11-19, after `reports/Competitor feature gap analysis.md`: must-haves 4 (part a only), 5 and 6
of its prioritized build list. Design decisions are the owner's delegation to me; the bar is robustness and
correctness, and where dormancy, prices or evidence are touched the conservative option wins. Branch
`admin-log-2026-11`. Nothing deploys without the owner.

**Decided by the owner on 2026-11-19:** reading more audit logs (`admin` now; `drive`, `token` and the login verdicts
later, each in its own spec) under `admin.reports.audit.readonly`, a scope the app already holds and Google verified on
2026-11-05, is approved. The justification text saved with Google is updated at the next scope request (§1.8).

**No new OAuth scope, no change to the consent screen, never a restricted scope.** Everything below reads Google's
`admin` audit log, the Directory, the usage report and the Licensing API under scopes already held. No new Google write:
the Archived User proposal is a REVIEW with a console link, and `ArchitectureTest` is unchanged. An optional read never
fails a scan, unknown stays unknown, and the savings figure does not move.

Rulings made while planning and building continue the record at 199 (`docs/decisions/2026-11-19-admin-log-rulings.md`).

## Google's documentation this rests on (fetched 2026-11-19)

| What | Where |
|---|---|
| Endpoint, parameters, response fields, 180-day clamp | [activities.list](https://developers.google.com/workspace/admin/reports/reference/rest/v1/activities/list) |
| The `admin` log's event types | [Admin event names](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-event-names) |
| User settings (`USER_SETTINGS`): suspend, delete, rename, admin privilege, 2SV off, email monitor, mailbox dump, data transfer, mail routing, token revocation | [Admin user settings events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-user-settings) |
| `ASSIGN_ROLE`, `UNASSIGN_ROLE` (`DELEGATED_ADMIN_SETTINGS`) | [Delegated admin settings events](https://developers.google.com/workspace/admin/reports/v1/reference/activity-ref-appendix-a/admin-deladmin-events) |
| `ENFORCE_STRONG_AUTHENTICATION`, less secure apps, trusted apps (`SECURITY_SETTINGS`) | [Security settings events](https://developers.google.com/workspace/admin/reports/v1/reference/activity-ref-appendix-a/admin-security-events) |
| `CHANGE_APPLICATION_SETTING` with `OLD_VALUE` / `NEW_VALUE` (`APPLICATION_SETTINGS`) | [Application settings events](https://developers.google.com/workspace/admin/reports/v1/reference/activity-ref-appendix-a/admin-application-events) |
| `CHANGE_EMAIL_SETTING`, `CHANGE_GMAIL_SETTING` (`EMAIL_SETTINGS`) | [Email settings events](https://developers.google.com/workspace/admin/reports/v1/reference/activity-ref-appendix-a/admin-gmail-events) |
| Licence events (read, then left out: "Decided against") | [Licences settings events](https://developers.google.com/workspace/admin/reports/v1/reference/activity-ref-appendix-a/admin-licenses-events) |
| Lag ("near real time, couple of minutes") and retention (6 months; admins cannot change or delete it) | [Data retention and lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times) |
| 20 days to restore a deleted user; restore needs a free licence of the old edition | [Restore a recently deleted user](https://knowledge.workspace.google.com/admin/users/restore-a-recently-deleted-user) |
| Archiving: may need an Archived User subscription; no sign-in; add-ons stay; the licence frees within 24 hours; unarchive fails without a free matching licence; no price published | [Archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts) |
| Archived User product `101034` and its SKUs | [Licensing products and SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products) |

There is no separate "data transfer" event category: `CREATE_DATA_TRANSFER_REQUEST` is a user-settings event. Mail
routing, email monitors and mailbox dumps are user-settings events too; the email settings page holds only
domain-level mail settings and quarantine actions.

## 1. The `admin` audit-log read

### 1.1 What is read: 36 event names, nothing else

One `activities.list` listing per event name (`applications/admin?eventName=X`), never the whole log. Asking per name
means Google sends only the events Radar uses, and the evidence holds nothing else (§1.4). Six groups:

| Group | Event names | Window |
|---|---|---|
| `ACCOUNTS` | `SUSPEND_USER`, `UNSUSPEND_USER`, `DELETE_USER`, `UNDELETE_USER`, `ARCHIVE_USER`, `UNARCHIVE_USER`, `RENAME_USER` | 180 days |
| `OFFBOARDING` | `CREATE_DATA_TRANSFER_REQUEST`, `MAIL_ROUTING_DESTINATION_ADDED`, `MAIL_ROUTING_DESTINATION_REMOVED`, `REVOKE_3LO_TOKEN`, `REVOKE_3LO_DEVICE_TOKENS`, `REVOKE_ASP`, `RESET_SIGNIN_COOKIES` | 180 days |
| `ADMIN_ACCESS` | `GRANT_ADMIN_PRIVILEGE`, `REVOKE_ADMIN_PRIVILEGE`, `GRANT_DELEGATED_ADMIN_PRIVILEGES`, `ASSIGN_ROLE`, `UNASSIGN_ROLE` | 180 days |
| `MAIL_ACCESS` | `CREATE_EMAIL_MONITOR`, `DELETE_EMAIL_MONITOR`, `REQUEST_MAILBOX_DUMP` | 180 days |
| `SIGN_IN` | `TURN_OFF_2_STEP_VERIFICATION`, `ENFORCE_STRONG_AUTHENTICATION`, `ALLOW_STRONG_AUTHENTICATION`, `CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS`, `WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED`, `ADD_TO_TRUSTED_OAUTH2_APPS`, `UNBLOCK_ALL_THIRD_PARTY_API_ACCESS` | 180 days |
| `SETTINGS` | `CHANGE_APPLICATION_SETTING`, `CREATE_APPLICATION_SETTING`, `DELETE_APPLICATION_SETTING`, `CHANGE_EMAIL_SETTING`, `CHANGE_GMAIL_SETTING`, `CREATE_GMAIL_SETTING`, `DELETE_GMAIL_SETTING` | 35 days |

The names live in one table in code (`google/AdminLogEvents.kt`): name, group, window and parameter whitelist. Nothing
outside that table is ever requested.

### 1.2 Window and paging

- **Every scan reads its whole window again**: `startTime` = scan start − window, no `endTime` (Google returns up to
  now). No incremental cursor: a full read cannot leave a gap after a failed scan, and dedupe (§1.3) makes repeats free.
  180 days is what Google keeps and what `activities.list` clamps to. Settings get 35 days because they are the noisy
  group and only the timeline and "this week" use them.
- `maxResults=1000`, a `PageCursor` as every listing, and **at most 5 pages per event name**. A name that needs more is
  `TOO_MANY_EVENTS`: unread on this scan, none of its rows written. Google states no order, so a partial listing could
  miss any event, and an incomplete read is never stored as a complete one.
- `fields=nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value,multiValue,boolValue,intValue)))`.
  No `ipAddress`, `ownerDomain`, `resourceDetails` or `actor.profileId` is asked for.
- **Failures, per name, the ruling 193 pattern:** a 401 or 403 means the scope is not granted: every remaining name is
  unread (`PERMISSION_DENIED`) without a request. A 400 or 404 on a name's first page is `NOT_READABLE` (recorded,
  treated as unknown, never as "none"). The first name that spends its retry budget makes every later name unread
  (`TRANSIENT_ERROR`) without a request, so an outage costs one budget, not 36. An unparseable page makes that name
  unread. A name's rows are kept only when all its pages were read.
- Cost: 36 requests per scan on a quiet domain, weekly. Each is one `scan_evidence` row.

### 1.3 Storage: V43, expand-only

```
admin_log_scan                      -- one row per scan, as addon_scan and forwarding_scan
  scan_job_id        uuid pk
  tenant_id          uuid not null → tenant on delete cascade
  fetched            boolean not null       -- false: the stage did not run or failed as a whole
  unavailable_reason text
  window_end         timestamptz not null   -- when the read ran; each group's start is window_end − its window
  read_events        text[] not null default '{}'
  unread_events      text[] not null default '{}'   -- refused, failed, truncated, unparseable
  not_readable_events text[] not null default '{}'  -- 400/404 on the first page
  unmatched_targets  int not null default 0
  fk (tenant_id, scan_job_id) → scan_job (tenant_id, id) on delete cascade

admin_log_event                     -- one row per Google event, deduped across scans
  tenant_id          uuid not null → tenant on delete cascade
  event_key          text not null          -- "{id.time}|{id.uniqueQualifier}|{name}|{index in item}", Google's own identity
  event_name         text not null
  event_group        text not null check in the six groups
  occurred_at        timestamptz not null
  actor_kind         text not null check in ('SEAT','OUTSIDE','SYSTEM','UNKNOWN')
  actor_seat_id      uuid                   -- SEAT only
  actor_domain       text                   -- OUTSIDE only: the domain, never the local part
  target_seat_id     uuid                   -- the account acted on, when matched
  target_kind        text not null check in ('SEAT','UNMATCHED','NONE')   -- NONE: a domain or OU setting
  details            jsonb not null default '{}'  check (octet_length(details::text) <= 4000)
  first_scan_job_id  uuid not null
  primary key (tenant_id, event_key)
  fk (tenant_id, first_scan_job_id) → scan_job (tenant_id, id) on delete cascade
  fk (tenant_id, target_seat_id) → seat (tenant_id, id) on delete set null (target_seat_id)
  fk (tenant_id, actor_seat_id)  → seat (tenant_id, id) on delete set null (actor_seat_id)
  index (tenant_id, occurred_at), index (tenant_id, target_seat_id)
```

- **Insert with `on conflict (tenant_id, event_key) do update`** only to fill a `target_seat_id` or `actor_seat_id` that
  was null and this scan can match; nothing else in a stored event ever changes. An audit event is Google's immutable
  fact, so storing it once per tenant rather than once per scan is correct, and it keeps 52 weekly copies out of the
  database.
- **A scan's view** of the log is: events whose name is in that scan's `read_events`, with `occurred_at` inside that
  group's window ending at `window_end`. A name not in `read_events` is unknown for that scan. `fetched = false` means the
  whole log is unknown for it.
- **Retention:** `RetentionScheduler.pruneAdminLog`, daily: an event is deleted once `occurred_at` is older than its
  group's window (180 or 35 days). Radar never keeps an admin-log event longer than the window it reads, which is never
  longer than Google keeps it. A pruned scan takes the events it first stored (they are past the window by then); a
  disconnected tenant takes everything. `admin_log_scan` follows its scan (12 months, as every per-scan table).
- `ScanFailureWriter`'s cleanup of a scan failed while finishing deletes its `admin_log_scan` row. Its events stay: they
  are Google's facts, not the scan's judgement, and a FAILED scan's view is never read, since no finished scan points at it.

### 1.4 What is stored, and what never is

**Who.** `USER_EMAIL` (and `DESTINATION_USER_EMAIL`) is matched, lower-cased, against the tenant's `seat` rows (the
current roster plus every account Radar has seen and still keeps), through the rename chain (§1.5). A match stores the
seat id, never the address. An address with no seat, or with two seats (a deleted account and a new one under the same
address), is `UNMATCHED`: unknown, never guessed. The actor: a seat when `actor.email` matches; `OUTSIDE` with only the
domain when it does not (a reseller, a deleted admin); `SYSTEM` when `actor.callerType` is not `USER`; `UNKNOWN` when
Google names nobody.

**Parameters, by whitelist.** `details` holds only:

| Events | Kept |
|---|---|
| `CREATE_DATA_TRANSFER_REQUEST` | `apps` (from `APPLICATION_NAME`, `value` or `multiValue`, each cut to 100 characters); `destinationSeatId`, or `destinationDomain` when it matches no seat |
| `MAIL_ROUTING_DESTINATION_ADDED` / `_REMOVED` | `destinationDomain` (from `NEW_VALUE` / `OLD_VALUE`), never the address |
| `CREATE_EMAIL_MONITOR` | `destinationDomain` (from `EMAIL_MONITOR_DEST_EMAIL`), `endsAt` (from `END_DATE_TIME`) |
| `DELETE_EMAIL_MONITOR` | `destinationDomain` |
| `ENFORCE_STRONG_AUTHENTICATION`, `ALLOW_STRONG_AUTHENTICATION`, `WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED` | `oldValue`, `newValue`, `scope` |
| `CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS` | `method` (`ALLOWED_TWO_STEP_VERIFICATION_METHOD`), `scope` |
| `ADD_TO_TRUSTED_OAUTH2_APPS` | `appName` (`OAUTH2_APP_NAME`), `scope` |
| `UNBLOCK_ALL_THIRD_PARTY_API_ACCESS` | `scope` |
| `CREATE_`/`CHANGE_`/`DELETE_APPLICATION_SETTING` | `application` (`APPLICATION_NAME`), `setting` (`SETTING_NAME`), `oldValue`, `newValue`, `scope` |
| `CHANGE_EMAIL_SETTING` | `setting`, `oldValue`, `newValue`, `scope` |
| `CHANGE_`/`CREATE_`/`DELETE_GMAIL_SETTING` | `setting` (`SETTING_NAME` only), `scope` |
| everything else | nothing beyond who, whom and when |

`scope` is `DOMAIN`, the OU path from `ORG_UNIT_NAME`, or `GROUP` (a group is named "a group", its address never kept).
Every kept value is cut to 120 characters, and any email address inside it is rewritten `***@domain`.

**Never stored, anywhere:** IP addresses; `SEARCH_QUERY_FOR_DUMP` and the dump's date range and package options;
`ROLE_NAME` and `ROLE_ID` (Google's page says they are "for future API use only" and must not be used for persistent
data), `ORG_UNIT_NAME` of a role assignment, `GRANT_DELEGATED_ADMIN_PRIVILEGES`' `NEW_VALUE`; `APP_ID`, `DEVICE_ID`,
`DEVICE_TYPE`, `ASP_ID`; `SETTING_DESCRIPTION` and `USER_DEFINED_SETTING_NAME` (free text an admin typed); `GROUP_EMAIL`;
the email monitor's levels; the local part of any address outside the seat list. `RENAME_USER`'s `NEW_VALUE` is read only
to build the rename chain.

**Data minimisation, stated:** the read is needed to say what changed and to show each leaver's steps. Asking per event
name keeps every other admin action out; the whitelist keeps every other parameter out; matching to seat ids keeps
addresses out of the new tables.

### 1.5 Renames

A `USER_EMAIL` is the address at the time of the event. `RENAME_USER` events in the window build a chain (old → new,
taking `USER_EMAIL` as the old address and `NEW_VALUE` as the new; to be confirmed live, §5), so an event logged under
an old address reaches the seat's current one. If `RENAME_USER` is unread on a scan, every "not seen in the log" claim
on that scan becomes unknown (§3.2): a rename could hide the event.

### 1.6 Evidence (Rule 9)

Every response is kept in `scan_evidence` for 30 days as `reports` / `activities.list admin {EVENT_NAME}`, after a
redaction like `redactForwardingAddresses`: every parameter not on the event's whitelist is removed, and every address
but `USER_EMAIL`, `DESTINATION_USER_EMAIL`, `RENAME_USER`'s `NEW_VALUE` and `actor.email` (the customer's own accounts,
needed to trace the match) becomes `***@domain`. The redaction runs before recording, so nothing outside the whitelist
reaches the database. Each event row keeps Google's `id.time` and `uniqueQualifier` in its key, and the screens show the
event name verbatim and its time, so after the 30 days an admin can still find it in the Admin console's admin log.

### 1.7 Isolation

`AdminLogStage`, run after `AddOnStage` in `ScanOrchestrator`, inside its own try/catch, with `stillInFlight` before it
and `recordUnavailable("ADMIN_LOG_STAGE_ERROR")` on failure, exactly like the other optional stages. It reads the roster
and the `seat` rows, and writes only its two tables. It never writes a verdict, a savings line or a price, and nothing in
the dormancy engine reads it: **an admin action is never a use signal** (Rule 2). The client method is
`getAdminLogEvents(since: Map<AdminLogGroup, Instant>): AdminLogListing`, optional with a default that says every name
is unread (`NOT_SUPPORTED`), never throwing, as `listAddOnAssignments`.

### 1.8 The justification text

Held in `docs/OAUTH-VERIFICATION.md` beside the storage wording, saved with the next scope request (owner, 2026-11-19).
Replaces the `admin.reports.audit.readonly` text:

> Optional features read the Reports API activity logs (`activities.list`), which the usage scope cannot read: (1) for
> Gemini add-on licences, the `gemini_in_workspace_apps` log, to show whether each licensed user uses Gemini; (2) the
> `login` log's `email_forwarding_out_of_domain` event, to warn the administrator about forwarding to an outside address
> (only the outside domain is kept); (3) the `vault` log, only to learn whether anyone used Google Vault recently; (4) a
> fixed list of `admin` log events, each requested by name: account suspension, deletion, archiving and renaming;
> offboarding steps (data transfer requests, mail routing, token revocation); admin privilege and role grants; email
> monitors and mailbox exports; 2-step verification and app access settings; and application setting changes. They
> show the administrator what changed in the Admin console this week and which offboarding steps each departing user
> has had. Only the event, its time, who made it and the account it concerns are kept, plus setting names and values;
> outside addresses are reduced to their domain, and no IP address or search query is kept. If an administrator
> declines the scope, the app still works and says it could not check.

## 2. Admin changes this week (#5)

### 2.1 What counts as "this week", once

For scan S, an event is **new on S** when it is in S's view and either occurred after P's `window_end`, or occurred in
the hour before P's `window_end` and was first stored by a scan other than P. P is, per event name, the latest earlier
finished scan that read that name; with no such P, "new" means the 7 days before S's `window_end`. Each event is so
reported on exactly one scan: the hour covers an event that landed after P read the log (Google's lag is minutes), and
the first-stored test keeps P's own events out of S. The briefing and the `CHANGES` routine both use "new on S"; the
Security timeline shows the view itself.

### 2.2 The briefing: a template-only part

`BriefingPart.ADMIN_LOG`, after `CHANGES`: `NUMBER, DONE, CHANGES, ADMIN_LOG, PROPOSE, WATCH`. Not in `MODEL_PARTS`:
the model never writes it, so `BriefingValidator` is untouched. `BriefingFacts.adminLog: BriefingAdminLog` (counts, a
`since` date, an `incomplete` flag; default empty, so a message queued before reads as before). Counts and kinds only:
`BriefingPrivacyTest` covers it, and no name, address, setting value or app name of a person is in it.

Lead, verbatim (bits in this order, each only when its count is above zero, joined with ", "):

> In Google's admin log since {D}: {bits}.

First look (no P): "In Google's admin log in the 7 days before this scan: {bits}."

| Bit | Counts |
|---|---|
| "{n} email {monitor/monitors} set up" | `CREATE_EMAIL_MONITOR` |
| "{n} mailbox {export/exports} requested" | `REQUEST_MAILBOX_DUMP` |
| "{n} {account/accounts} given admin rights" | distinct target seats (or unmatched targets) of `GRANT_ADMIN_PRIVILEGE`, `GRANT_DELEGATED_ADMIN_PRIVILEGES`, `ASSIGN_ROLE` |
| "2-step verification turned off for {n} {account/accounts}" | distinct targets of `TURN_OFF_2_STEP_VERIFICATION` |
| "{n} sign-in or app access {setting/settings} changed" | the other `SIGN_IN` events |
| "{n} {account/accounts} suspended" | `SUSPEND_USER`, distinct targets |
| "{n} deleted" | `DELETE_USER`, distinct targets |
| "{n} data {transfer/transfers} requested" | `CREATE_DATA_TRANSFER_REQUEST` |
| "{n} app {setting/settings} changed in {m} {app/apps}" | the `SETTINGS` group; `m` = distinct `application` (Gmail settings count as Gmail) |

Then, when any name was unread on S: " Part of the log could not be read on this scan." Unsuspensions, restores,
renames, role removals, routing, token revocations and monitor removals are not in the email: they are the timeline's
and the checklist's. When the whole log is unread, there is no part; the email says "Google's admin log could not be
read on this scan." under the coverage note **only when the previous finished scan read it** (a scope never granted
would otherwise repeat the line every week). Headline, when this is the only part: "Admin changes on {domain}". A week
with an `ADMIN_LOG` part is never quiet.

**Overlap with `CHANGES`:** its "new admin roles" bit is a diff of two scans' hygiene reports. When S read every
`ADMIN_ACCESS` name, `CHANGES` drops that bit and `ADMIN_LOG` states the grants, so one fact is not said twice; when it
did not, `CHANGES` keeps it.

### 2.3 The Security screen: a timeline

A section above Account hygiene, from `GET /api/v1/scans/{jobId}/admin-log` (the scan's view, newest first; same
entitlement as the Security screen). The app names people (as People does); the email does not.

- Title "Admin changes". Intro: "From Google's admin log: what was changed in the Admin console in the last 30 days. Radar
  reads the log; it changes nothing."
- Grouped by day in the tenant's zone; each row: time, sentence, Google's event name in small type, and the evidence
  link while the response is kept.
- Filter chips: "Everything", "Access and sign-in" (`ADMIN_ACCESS`, `MAIL_ACCESS`, `SIGN_IN`), "Accounts and leavers"
  (`ACCOUNTS`, `OFFBOARDING`), "Settings".
- "Show 6 months" extends the list to each group's window; the settings line then says "Setting changes are kept for 35
  days."
- **Noisy settings:** never itemised at the top level. One row per application per day: "{actor} changed {n} {app}
  settings", expanding to one line per setting. Repeated changes of one setting that day collapse to its first old value
  and last new value with "(changed {k} times)". Values are Google's, shown verbatim as cut and redacted, followed by "…"
  when cut.
- Not a finding and no proposal (see "Decided against").

Sentences, verbatim (`{actor}` is the seat's address; "an admin at {domain}" for `OUTSIDE`; "Google or an automated
process" for `SYSTEM`; "someone the log does not name" for `UNKNOWN`. `{target}` is the address; "an account Radar has no
record of" for `UNMATCHED`. `{scope}` is "the whole domain", the OU path, or "a group"):

| Event | Sentence |
|---|---|
| `GRANT_ADMIN_PRIVILEGE` | {actor} gave {target} admin privileges |
| `REVOKE_ADMIN_PRIVILEGE` | {actor} removed admin privileges from {target} |
| `GRANT_DELEGATED_ADMIN_PRIVILEGES` | {actor} gave {target} a delegated admin privilege |
| `ASSIGN_ROLE` / `UNASSIGN_ROLE` | {actor} assigned {target} an admin role / {actor} removed an admin role from {target} |
| `TURN_OFF_2_STEP_VERIFICATION` | {actor} turned off 2-step verification for {target} |
| `ENFORCE_STRONG_AUTHENTICATION` | {actor} changed 2-step verification enforcement for {scope}: {old} → {new} |
| `ALLOW_STRONG_AUTHENTICATION` | {actor} changed whether users may use 2-step verification: {old} → {new} |
| `CHANGE_ALLOWED_TWO_STEP_VERIFICATION_METHODS` | {actor} set the allowed 2-step verification methods for {scope} to {method} |
| `WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED` | {actor} changed less secure app access for {scope}: {old} → {new} |
| `ADD_TO_TRUSTED_OAUTH2_APPS` | {actor} marked the app {appName} as trusted for {scope} |
| `UNBLOCK_ALL_THIRD_PARTY_API_ACCESS` | {actor} unblocked third-party app access for {scope} |
| `CREATE_EMAIL_MONITOR` | {actor} set up an email monitor copying {target}'s mail to an address at {domain}{, until {endsAt}} |
| `DELETE_EMAIL_MONITOR` | {actor} removed an email monitor on {target}'s mail |
| `REQUEST_MAILBOX_DUMP` | {actor} requested an export of {target}'s mailbox |
| `SUSPEND_USER` / `UNSUSPEND_USER` | {actor} suspended {target} / {actor} unsuspended {target} |
| `DELETE_USER` / `UNDELETE_USER` | {actor} deleted {target} / {actor} restored {target} |
| `ARCHIVE_USER` / `UNARCHIVE_USER` | {actor} archived {target} / {actor} unarchived {target} |
| `RENAME_USER` | {actor} changed {target}'s address |
| `CREATE_DATA_TRANSFER_REQUEST` | {actor} requested a transfer of {target}'s {apps} data to {destination} |
| `MAIL_ROUTING_DESTINATION_ADDED` / `_REMOVED` | {actor} routed {target}'s mail to an address at {domain} / {actor} stopped routing {target}'s mail to an address at {domain} |
| `REVOKE_3LO_TOKEN` | {actor} revoked an app's access to {target}'s account |
| `REVOKE_3LO_DEVICE_TOKENS` | {actor} revoked a device's access to {target}'s account |
| `REVOKE_ASP` | {actor} revoked an app password of {target} |
| `RESET_SIGNIN_COOKIES` | {actor} signed {target} out of every session |
| settings line | {setting}: {old} → {new} · {setting} set to {new} · {setting} removed (was {old}) · {setting} was changed (Gmail) |

States: all read and nothing found: "No changes of the kinds Radar reads in the last 30 days." Partly unread: "Part of
Google's admin log could not be read on this scan ({groups}). Changes of those kinds are not listed, which does not mean
there were none." Not read: "Google's admin log could not be read on this scan, so no admin changes are shown. That does
not mean there were none." Under the list: "Radar reads admin access, sign-in protection, access to someone's mail,
account changes, offboarding steps and app settings. Google keeps this log for 6 months."

### 2.4 Home

Home's "What changed" card shows the `ADMIN_LOG` lead line, from the same facts, with a link "See admin changes" to
Security. Nothing else on Home changes.

### 2.5 One enrichment of an existing review

`ADMIN_ROLE` with `newSinceLastScan` gains `grantedOn` (the tenant-zone date of the latest `ADMIN_ACCESS` grant to that
seat new on this scan), and its review reads: "This account was given an admin role on {D} (Google's admin log). Check
that it is intended." Without a matched event the sentence is unchanged.

## 3. The leaver checklist (#6)

### 3.1 Whom it covers

Every seat with an open `SUSPENDED_STILL_LICENSED` or `USER_GONE` finding on the scan: the existing leaver check (11-05
§5). Computed at read time from the scan's stored view, never stored as text, so it cannot go stale. Shown:

- **People:** a "Leavers" section (beside "Archived accounts"), one entry per seat, expandable, from
  `GET /api/v1/scans/{jobId}/leavers` (same entitlement as People).
- **Home and `/p/{id}`:** the release card of a suspended seat and the `USER_GONE` review card show a one-line summary
  ("3 of 5 steps seen in Google's admin log") and "Open the leaver checklist".
- **Not in email:** it is per person, and the email names nobody.

Intro, verbatim: "Suspended accounts that still hold a licence, and accounts gone since the last scan, with what Google's
admin log shows for each offboarding step. A step the log does not show may still have been done another way."

### 3.2 Step status

Each step is **Seen** (with its date), **Not seen** ("not in the admin log since {W}", W the start of the group's window
in the tenant's zone), or **Unknown** ("Could not check on this scan"). Unknown whenever: the scan's log was not
fetched; the step's event names are unread; `RENAME_USER` is unread; or the seat's own events could be under an address
that did not match (the scan had unmatched targets, and the seat has no matched event at all). "Not seen" never reads as
"not done": every step's not-seen line says what the log cannot see.

| Step | Seen | Not seen |
|---|---|---|
| Suspended (suspended seats) | "Suspended on {D} by {actor}." (latest `SUSPEND_USER`) | "Suspended. The admin log since {W} does not say when: it may be older, or Google may have suspended it." |
| Deleted (gone seats) | "Deleted on {D} by {actor}." (latest `DELETE_USER`) | the existing `USER_GONE` sentence's facts: "Gone after {goneAfter}. The admin log since {W} shows no deletion." |
| Data transfer | "Transfer of {apps} to {destination} requested on {D}. The log does not show whether it finished: check Data transfers in the Admin console." | "No transfer requested in the admin log since {W}." |
| Mail | "Routed to an address at {domain} since {D}." (an `_ADDED` with no later `_REMOVED` for that domain); and from feature 14: "Forwarding to {domain} turned on {D} by the account itself." | "No mail routing for this account in the admin log since {W}. A Gmail routing rule, a group or a delegate would not show here." |
| App access and sign-in | "App access revoked on {D}." / "Signed out of every session on {D}." (latest of the `REVOKE_*` and `RESET_SIGNIN_COOKIES`) | "No app access revoked in the admin log since {W}." |
| Storage (suspended seats) | From the leaver storage read: "Holds about {S} GB (Google's usage report of {date})." or "Holds less than 1 GB …" (ruling 107) | "Not known on this scan." |
| Restore window (deleted, Seen only) | "Google lets you restore a deleted user for 20 days. Restore by {E}: {N} days left." / "Restore by {E}: today is the last whole day." / "The window may have closed on {T+20}." | — |
| Mail access by admins (only when seen) | "Mailbox export requested on {D}." / "Email monitor set up on {D}{, until {endsAt}}." | not shown |
| Not visible to Radar | "Groups, devices, Gmail delegates and files shared with others are not in what Radar reads. Check them in the Admin console:" with links Users, Groups, Devices | — |

**Dates.** T is the `DELETE_USER` time. E = T's date in the tenant's zone + 19, the last whole day always inside the 20
days (the ruling 114 reasoning). N = E − today in the tenant's zone, computed when the screen is asked, never stored.

**Console links.** `CONSOLE_USERS` (`https://admin.google.com/ac/users`, already used) for every step. Groups
(`https://admin.google.com/ac/groups`), Devices (`https://admin.google.com/ac/devices`) and Data transfers are added only
once checked live (§5); until then the "not visible" line links Users alone.

### 3.3 The stored sentence a deletion date improves

`USER_GONE` details gain `deletedOn` (the tenant-zone date of the matched `DELETE_USER`, new on this scan or in the view),
and its review reads:

> This account was deleted on {D} (Google's admin log). If its Drive files were not transferred, Google lets you restore
> it for 20 days, so act by {D + 19} at the latest; after that the window may have closed. Check its mail too.

It names a date, never "N days left", so it stays true however long it is stored (ruling 131). A review made on a scan
that could not read the log keeps the `goneAfter` sentence; nothing rewrites it later. The release sentence of a
suspended seat is unchanged: the checklist carries the rest.

## 4. Archived User as the alternative to release (#4a)

### 4.1 When the review is raised

A `REVIEW` proposal, `about = SUSPENDED_STILL_LICENSED` (so its key never collides with the seat's releases), for an
open, HIGH-confidence, `OPEN` `SUSPENDED_STILL_LICENSED` finding whose seat passes `writeBlocker`, is not ignored, and:

- holds a Workspace SKU with an Archived User SKU in Google's table (`AddOnProducts.ARCHIVED_USER_SKU_FOR`):
  `1010020027` → `1010340005`, `1010020028` → `1010340006`, `1010020025` → `1010340003`, `1010020026` → `1010340004`,
  `1010020020` → `1010340001`, G Suite Business (`Google-Apps-Unlimited`) → `1010340002`. Any other edition gets no review;
- does not already hold an Archived User licence on this scan.

Raised **once per finding**: `ProposalContext.raisedReviewKeys` (every REVIEW key the tenant has had in any state in the
last 365 days) must not contain it. That reaches findings opened before the deploy, and a review marked done, declined
or expired is not raised again while the finding stays open. No figure, `Realisable.NONE`, link `CONSOLE_USERS`. No
`ARCHIVE` action exists (part b needs `admin.directory.user`, unverified).

### 4.2 The price, Rule 3

The Archived User price is **only ever the admin's own** (`ADMIN_DECLARED`). No list price is seeded for `101034`, and no
third-party figure is used. Settings' price list gains, for each Workspace SKU in the roster that maps to one, its Archived
User SKU under "Optional: what an Archived User licence costs you", price only (`seatsDeclarable: false`, ruling 184);
`isKnownSku` accepts those SKUs. The review's text carries the figures; the review carries no figure of its own, so
nothing sums it and no total moves.

### 4.3 Verbatim text (`ProposalText.archiveInstead`)

Sentence 1, always:
> If you need to keep this person's mail and files, archiving the account keeps them without {a/an} {SKU} licence:
> Google bills {a/an} {AU SKU} licence instead, and frees the {SKU} licence for reassignment within 24 hours.

Sentence 2, the price:
- Both priced, one currency, AU lower: "With the price you entered, that is {A} {CUR} a month instead of {P} {CUR}{ (list price)}."
- AU not lower: "With the price you entered, {A} {CUR} a month, archiving does not cost less than this licence ({P} {CUR})."
- AU priced, seat unpriced: "You entered {A} {CUR} a month for it; no price is known for this licence to compare with."
- No AU price: "Google publishes no Archived User price. Enter what you pay for {AU SKU} in Settings to compare."

Sentence 3, the subscription, from the add-on read (rulings 164 onwards):
- Product `101034` READ on this scan with at least one assignment: "Your domain already has {n} {account/accounts} on
  Archived User licences; check that one is free before archiving."
- Anything else (read with none, not readable, unread): "You may need to buy an Archived User subscription first; the
  Admin console offers it when you archive." A listing with no assignment never proves there is no subscription, so
  the sentence never says there is none.

Sentence 4, always:
> An archived account cannot sign in, and add-on licences such as Vault or Voice stay on it until you remove them. To
> bring it back later you need a free {SKU} licence; without one, unarchiving fails.

Sentence 5, always: "What freeing the licence saves depends on your plan, as for a release."

## 5. Testing: the stub, and what only live Google settles

**The e2e stub** gains `applications/admin`: it refuses any `eventName` outside the 36, applies the `fields` mask, checks
`startTime` against each group's window, and pages. Fixture events: `admin@` suspends `leaver@` 40 days ago, requests a
transfer of "Drive and Docs" to `alice@`, routes `leaver@`'s mail to `alice@`, revokes a token; `small@` suspended with
nothing else, plus a `REQUEST_MAILBOX_DUMP` on her carrying a `SEARCH_QUERY_FOR_DUMP` (which must reach no table and no
evidence row); a `CREATE_EMAIL_MONITOR` on `bob@` to `audit.outside.example`; `TURN_OFF_2_STEP_VERIFICATION` on `erin@`;
`scenario/next` adds `DELETE_USER` for `erin@`; a `RENAME_USER` chain putting an old event under `small@`'s current
address; an actor `reseller@partner.example`; six `CHANGE_APPLICATION_SETTING` on Gmail in one day, one with an address
in `NEW_VALUE`. Scenarios `admin-log-refused` (403 on the first name), `admin-log-flood` (six pages of
`CHANGE_APPLICATION_SETTING`: that name unread, the rest read) and `admin-log-unknown-event` (400 for one name). The
checklist in `docs/E2E.md` gains a step 10: the log shows 36 admin requests and no request without `eventName`; Security's
timeline and its states; People's Leavers with each status; the deletion date and restore countdown under a moved clock;
the briefing's `ADMIN_LOG` line on a second scan and its absence on a third with nothing new; the Archived User review on
`leaver@` and `small@` with and without a declared price; `/__e2e/status` clean.

Unit tests pin: the redaction (whitelist, `***@domain`, no `SEARCH_QUERY_FOR_DUMP`), "new on S" across lag, failed scans
and unread names, every unknown path, the rename chain, the restore dates at the edges of the day, the AU sentences, and
that the stage cannot change a savings figure or a verdict.

**Checked live, on the owner's tenant, before deploy.** The stub proves our request and parsing, not Google's answers.
Recommended with the existing unlicensed Demo User, so nothing is bought: suspend and unsuspend; request a data transfer
to the admin; add and remove a mail routing destination; revoke its tokens; rename and rename back; then scan and read
the evidence. Deleting it is the owner's call (restore within 20 days). To settle:

1. That `eventName=X` filters as documented, one name per request (the reference does not say whether a list is accepted).
2. That `USER_EMAIL` names the account acted on, and `actor.email` the admin, for each event above.
3. `RENAME_USER`: whether `USER_EMAIL` is the old address and `NEW_VALUE` the new one.
4. `APPLICATION_NAME` on a data transfer: `value` or `multiValue`, and its wording.
5. Whether deleting a user with "transfer data" in the delete dialog logs `CREATE_DATA_TRANSFER_REQUEST`.
6. Whether a suspension by Google (not an admin) logs `SUSPEND_USER`.
7. The shape of `OLD_VALUE`/`NEW_VALUE` on real setting changes, and `callerType` on automated ones.
8. The `id.time` format (the reference says epoch seconds; the forwarding parser reads RFC 3339 and works live).
9. Whether `GRANT_ADMIN_PRIVILEGE` is logged for a super admin grant, and `ASSIGN_ROLE` for a delegated one.
10. The console paths for Groups, Devices, Data transfers and the admin log.
11. Archived User: that Licensing lists `101034` assignments for archived accounts (the add-on read assumes it).

### Checked live 2026-11-19

On the owner's tenant (APIs Explorer, `admin.reports.audit.readonly`, `applicationName=admin`). The plan
(`docs/superpowers/plans/2026-11-19-admin-log.md`, rulings 230 to 236) builds these in; where they change this spec, the plan wins.

- `eventName` takes one name: "SUSPEND_USER,DELETE_USER" gives a 400, "Invalid request: filter.event_type doesn't follow \w+
  pattern". One request per name, as §1.2 chose; that 400 on a name's first page is NOT_READABLE for the name (item 1 settled).
- `id.time` is RFC 3339 with milliseconds, e.g. `2026-11-12T10:07:47.011Z`, not epoch (item 8 settled; the parser stays tolerant).
- An unfiltered page came newest first. Nothing relies on order.
- `USER_EMAIL` is the account acted on (`SUSPEND_USER`, `DELETE_USER`, `CREATE_USER`, `ADD_NICKNAME`) (item 2 settled for these).
- **Making a user super admin logged `ASSIGN_ROLE`** (type `DELEGATED_ADMIN_SETTINGS`) with `ROLE_NAME` `_SEED_ADMIN_ROLE`, not
  `GRANT_ADMIN_PRIVILEGE` (item 9). `ROLE_NAME` stays unstored; a derived `superAdminRole: true` is kept, so the timeline can
  say "made {target} a super admin".
- The `admin` log is returned on Business Starter (`APPLICATION_EDITION` `business_starter_2021`).
- `actor.callerType` is `USER` for console actions and `KEY` for automated ones (item 7). Automated events are shown on the
  timeline and never counted in the briefing.
- **Settings are noisy and carry huge values:** a Gmail footer rule's `NEW_VALUE` was a long HTML footer, logged twice at the
  same second (editions `business_starter_2021` and `guest`), and `CHANGE_EMAIL_SETTING` beside a Gmail
  `CHANGE_APPLICATION_SETTING` for one change. **A setting's values are not stored at all** (tables or evidence), only its
  application, name and scope; §1.4's settings rows and §2.3's settings line change accordingly; duplicates count once.
- Seen live and worth reading, so the read is **42** names: `AUTHORIZE_API_CLIENT_ACCESS` and `ADD_APPLICATION` (with the
  documented `REMOVE_API_CLIENT_ACCESS`, `REMOVE_APPLICATION`; new group `APP_ACCESS`), and `CHANGE_LICENSE_AUTO_ASSIGN` (with the
  documented `UPDATE_DYNAMIC_LICENSE`; new group `LICENSING`): automatic licensing can hand a released licence to someone else
  (ruling 92), so it is the briefing's first bit, with a warning.
- No `CREATE_DATA_TRANSFER_REQUEST` was logged when the reviewer account was deleted without a transfer (expected). No
  `RENAME_USER` was available to check (item 3 still open).

## 6. Privacy, DPA and the data inventory

`docs/DATA-INVENTORY.md` gains `admin_log_scan` and `admin_log_event` (who did which of the listed admin actions to which
account and when, by seat id; setting names and values with addresses reduced to domains; data transfer app names;
outside destinations as domains; kept 180 days, setting changes 35, deleted with the tenant), the new evidence rows, and
`deletedOn` and `grantedOn` in `agent_finding`. The privacy policy and the DPA annex add, under the audit scope:

> **Admin log.** A fixed list of Admin console events from Google's admin audit log: account suspension, deletion,
> archiving and renaming; offboarding steps (data transfer requests, mail routing, token revocation); admin privilege
> and role changes; email monitors and mailbox export requests; 2-step verification and app access settings; and
> application setting changes. We keep the event, its time, the account that made it and the account it concerns, and
> for settings their names and values. Addresses outside your accounts are reduced to their domain; we never keep IP
> addresses, export search terms or text an administrator typed into a rule's description. Kept for 180 days (setting
> changes 35 days), never longer than Google keeps the log, and deleted when you disconnect.

Both documents are dated the day the wording ships, as ruling 190 did; the wording is factual and covered by the owner's
delegation, but nothing deploys before the owner has seen it.

## Decided against

- **A finding or REVIEW per admin event.** An event is a past fact, not an open situation: it can never resolve, and a
  card per settings change would bury the proposals that save money. The existing state findings (`ADMIN_ROLE`,
  `NO_2SV`, `MAIL_FORWARDED_OUTSIDE`) stay the open situations; the log dates them (§2.5).
- **Reading the whole `admin` log and filtering locally.** The evidence would hold every admin action and parameter of
  the domain. Per-name requests cost 36 small calls and keep the rest out.
- **Licence events** (`USER_LICENSE_REVOKE`, `USER_LICENSE_ASSIGNMENT`, …). Radar already reads licences from Licensing,
  and its own releases would appear as "admin changes".
- **Storing `ROLE_NAME`.** Google says not to persist it; "an admin role" is what the copy says.
- **Data transfer completion.** Only the Data Transfer API knows it, under `admin.datatransfer`, a new scope.
- **The ARCHIVE action (#4b)**, a priced keep-archive-delete comparison from any figure but the admin's, and any Archived
  User figure in a total.
- **The admin log as a dormancy signal.** Rule 2 is Reports usage activity; an admin's console work is not the account's use.
- **Model wording for `ADMIN_LOG`**, and setting values, app names of a person's data or any name in the email.
- **An incremental read window.** A full re-read cannot leave a gap; the store dedupes.
- **The daily light poll (#24)**, the `drive`, `token` and login-verdict logs (#13, #16), Groups, devices and delegates
  (new scopes): each later, in its own spec.
- **`CREATE_USER`, `CHANGE_PASSWORD`, recovery-detail and scratch-code events.** New users are `NEW_USER` already; the
  rest are routine help-desk work that would make the timeline noise.

## What could not be verified in Google's documentation

The items in §5's live list, and: whether `GRANT_ADMIN_PRIVILEGE` means super admin (the page says only "admin
privileges"); what `_SEED_ADMIN_ROLE` is; any ordering of `activities.list` results; and whether every Business edition
returns the `admin` log through the API (no edition note is given for it, unlike `drive`).
