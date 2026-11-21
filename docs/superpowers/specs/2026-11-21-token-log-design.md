# Apps people asked for, and access given or removed, from Google's token log (2026-11-21)

Research item #21 of `reports/Competitor feature gap analysis.md`, "Token log: apps users asked for, apps still pulling data".
It extends should-have #9, the app list on Security (`getAuthorizedApps`, spec 2026-11-20 §7). Design decisions are the
owner's delegation to me; the bar is robustness and correctness, and where evidence is touched the conservative option wins.
Branch `token-log-2026-11`. Amended by the fix wave of 2026-11-21 (rulings 827 to 836; re-review rulings 837, 838). Rulings 800 to 849 (`docs/decisions/2026-11-21-token-log-rulings.md`). Nothing deploys without
the owner, and the flag stays off until the live checks in §8.

**No new OAuth scope, no consent-screen change, no Google write.** The read is the Reports API `activities.list` for
`applicationName=token`, under `admin.reports.audit.readonly`, which the app holds and Google verified on 2026-11-05. The
three writes in `google/write/` are unchanged. An optional read never fails a scan, unknown is never "none", nothing here is
a use signal (Rule 2), and no savings figure moves.

## Google's documentation this rests on (fetched 2026-11-21)

| What | Where |
|---|---|
| The `token` log, `applicationName=token`, event type `auth`, five events: `activity` ("Access activity for an application"), `authorize` ("A user authorized access to an application for their data"), `deny` ("Access denied for an application"), `request` ("Access requested for an application"), `revoke` ("Access revoked for an application to a users data") | [OAuth Token Audit activity events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/token) |
| Parameters. Every event: `app_name` ("The application for which access was granted or revoked"), `client_id` ("Client ID to which access has been granted or revoked"), `client_type` (`WEB`, `NATIVE_IOS`, … `TYPE_UNSPECIFIED`). `authorize`, `deny`, `request`, `revoke`: `scope` (string), `scope_data` (message). `request` only: `requester_email` ("App requester email"), `app_request_info` (`APP_REQUEST_TYPE_DELEGATED`, `APP_REQUEST_TYPE_INDIVIDUAL`). `activity` only: `api_name`, `method_name`, `num_response_bytes`, `product_bucket`. `deny` only: `rejection_type` | same |
| "API call events are available only for Enterprise Plus, Education Plus, Enterprise Standard, Education Standard, and Cloud Identity Premium" | [OAuth log events (Admin Help)](https://knowledge.workspace.google.com/admin/reports/oauth-log-events) |
| Token log events lag "A couple of hours" (OAuth "Up to a few hours"); data kept 6 months | [Data retention and lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times) |
| Requests: Menu, Security, Access and data control, API controls; "Apps pending review" under App access control; Service Settings administrator privilege; "If you don't configure access to an app within 6 months, the app is automatically removed from the pending review list"; "not available for Google Workspace for Education" | [Review & manage third-party app access requests](https://knowledge.workspace.google.com/admin/apps/review-and-manage-third-party-app-access-requests) |

**What the documentation does not settle** (each a live check, §8): whether `request` events reach the API on Business
editions; whether a request's `actor.email` is the requester, and whether `requester_email` is always set; who the actor of
a `revoke` is (the user, or the admin who removed it); whether `authorize` lists Google's own clients (phones, Drive for
desktop) beside third-party apps; whether `client_id` is always present; `id.time`'s format (RFC 3339 in the admin log).

## 1. What Radar shows, and what it does not claim

A section on Security, **"App requests and recent access changes"**, anchor `#app-requests`, right after "Apps with access to
your users' data" (`AuthorizedAppsList`). For the last 30 days, per app:

- **Apps people asked for** (`request`): how many people asked, how many requests, and the last day one was made. With the
  app's client ID, which is what API controls searches by.
- **Access given or removed** (`authorize`, `revoke`): how many people gave the app access and the last day, and the last day
  access was removed.

What it never claims, and the screen says so where it matters:

- **Whether an app is still pulling data, or idle.** Google writes the API-call events (`activity`) only for Enterprise
  Standard and Plus, Education Standard and Plus, and Cloud Identity Premium. On a Business edition (the buyer, CLAUDE.md §1)
  the log has none, so silence cannot mean idle. On the editions that have them they are one event per call, a volume that
  does not fit a weekly scan. Not read, not built (ruling 802).
- **Whether a request was answered.** The log records the request. Radar cannot see the decision, and says so.
- **Who.** No address is kept, shown or mailed (ruling 809). Google's "Apps pending review" shows who and which
  organisational units.
- **"None" from a read that was refused, cut short or not made** (§3).
- **A join to the app list above.** The list comes from the customer usage report and Radar keeps only names there; the two
  sources share no key Radar stores, and a name may differ between them. The section stands on its own (ruling 812).

## 2. The read

`GET {admin}/admin/reports/v1/activity/users/all/applications/token?eventName={name}&startTime={start}&maxResults=1000&fields=…`,
one name per request (a list of names is a 400, live 2026-11-19), in this order: `request`, `revoke`, `authorize`. The order
puts the smallest and most telling first, so a flood of grants cannot starve requests. The names, the parameter whitelist,
the caps and the mask live in `google/TokenLogEvents.kt`.

- **Window: 30 days**, `startTime` = scan start − 30 days, no `endTime`, re-read in full every scan, no cursor.
- **Mask:** `nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value)))`.
  Only `value`: `scope_data` (a message), any list of scopes in `multiValue`, `ipAddress` and `actor.profileId` never arrive.
  A single-string `scope` would arrive in `value`; it is dropped before anything is recorded (§4).
- **Caps:** 5 pages a name, 12 a scan, 60 seconds for the stage (`TokenLogRead`). A name cut short is **PARTIAL**: what was
  read counts ("at least"), and nothing is claimed absent for it. A name never started is UNREAD (`TIME_BUDGET`, `PAGE_CAP`).
- **Failures, the Drive read's pattern (Drive rulings 655, 688):** a 401, or a 403 whose reason is `insufficientPermissions` or
  `ACCESS_TOKEN_SCOPE_INSUFFICIENT`, is the scope not granted: every remaining name UNREAD (`PERMISSION_DENIED`) without a
  request. Any other 403 on the **first** name's first page is **REFUSED**: Google's status and reason code are kept, never the
  message; nothing else is asked. A later 403 is `PERMISSION_DENIED` from there on. A 400/404 on **any** name's first page, the
  first included, is that name NOT_READABLE and the other names are still asked (amended by ruling 829). A spent retry budget makes every later name UNREAD (`TRANSIENT_ERROR`). An item whose
  `id.time` cannot be read makes the page unreadable, as in the admin log: the name is cut there.
- The budgeted page fetch is the Drive read's, generalised (`fetchLogPage`): same retries, same error-body redaction.

### 2.1 Per event, in memory

- **App key:** `client_id` when it is 1 to 200 characters of `[A-Za-z0-9._-]`, else the trimmed, lower-cased `app_name`, else
  none: an event with neither is counted in `unattributed_events` only.
- **App name:** the latest event's non-empty `app_name`, any address in it reduced to `***@domain` (ruling 827), cut to 200
  characters (never splitting a surrogate pair).
- **Person:** `request`: `requester_email`, else `actor.email`; `authorize` and `revoke`: `actor.email`; lower-cased. Held
  in memory for one call, as a per-call ordinal (`p1`, `p2`, …) from the moment the page is parsed: the address never leaves
  the client.
- Each Google event (`{id.time}|{id.uniqueQualifier}|{name}|{index}`) counts once, even if a page repeats. Without a
  `uniqueQualifier`, the item's page and index stand in for it, so two events at one time are never collapsed (ruling 828).

### 2.2 Per app, stored

| Column | From |
|---|---|
| `requests`, `requesters`, `unidentified_requests`, `last_requested_at` | `request` events, distinct people, events naming nobody (then the people count is "at least", ruling 831), the latest |
| `grants`, `granters`, `unidentified_grants`, `last_granted_at` | `authorize` events, distinct people, events naming nobody, the latest |
| `revokes`, `last_revoked_at` | `revoke` events, the latest. **No people count**: the actor may be the admin (ruling 810) |

Rows are ordered by requesters, then granters, then the latest date, and at most **200** are kept; `more_apps` counts the rest.
Per scan, events that named no app are counted per name (`unattributed_requests`, `_grants`, `_revokes`, ruling 830).

## 3. Unknown is never "none"

| State | When | Section |
|---|---|---|
| `READ` | all three names read in full | counts are exact for what the log records |
| `PARTIAL` | at least one page read, and some name PARTIAL, UNREAD or NOT_READABLE | each part says which; "at least" where cut |
| `REFUSED` | the first name refused | "Google did not return its token log for your domain (Google's answer: {status} {reason}). … Radar cannot say whether anyone asked for an app." |
| `UNREAD` | scope not granted, outage before any page, the stage threw (`TOKEN_LOG_STAGE_ERROR`), or no row | "Google's token log could not be read on this scan, so nothing is shown here. That does not mean nobody asked for an app." |
| `OFF` | `TOKEN_LOG_ENABLED` false | no section; the endpoint answers `{state: OFF}` |
| `WAITING` | the scan has not finished | "The scan is still running. App requests appear when it finishes." |

Each part has its own name state. "Nobody asked for an app from {start} to {end}, as far as Google's token log shows." only
when `request` was READ **and no request event named no app**; otherwise "Google's token log has {n} requests that named no
app, so Radar cannot say which apps were asked for." "Nobody gave or removed access …" only when `authorize` and `revoke` were
both READ and none of their events named no app (ruling 830). The section names its days, the window's start to the scan's day
(ruling 833). A part whose
name was not read says so in words ("requests", "access given", "access removed"), never Google's event names.

## 4. Privacy: what is kept, and what never is

- **Kept** (V49): per app, its client ID, its name (addresses in it masked), counts (including events naming nobody) and three dates; per scan, states, reason codes, counts, the
  window. Retention: app rows 180 days after the scan's window end (what Google keeps), the scan row follows its scan,
  evidence 30 days, everything goes on disconnect (cascade from `tenant`).
- **Never kept:** an address (requester, actor, admin), a scope, `scope_data`, an IP address, Google's error message.
- **Evidence (Rule 9):** each page is one `scan_evidence` row, `reports` / `activities.list token {name}`, rebuilt by
  `TokenLogEvidence.rebuild` before `recordRaw`: per item `id.time`, `id.uniqueQualifier`, `actor.callerType`; per event of the
  requested name `type`, `name`, `app_name` (cut to 200), `client_id` (cut to 200), `client_type`, `app_request_info`, and
  `radarPerson` (the per-call ordinal of the person counted). `radarEventsOnPage` says how many events the page held. A count
  of people is the count of distinct `radarPerson` values in that scan's rows for the app.
- **Logs:** one INFO line per scan with each name's state, pages, events and reason, the app count and the unattributed
  count; never an address, an app name or a client ID.
- `docs/DATA-INVENTORY.md`, the privacy policy and the DPA gain the token log line (dated 2026-11-21).

## 5. Surfaces

- **Security** only. Not a finding, not a review, not in the briefing, not on Home, not an Ask chip (ruling 813).
- `GET /api/v1/scans/{jobId}/token-log`, the Security screen's entitlement (401 without a session, 404 for another tenant's
  scan, 409 on a FAILED one). Rows only for READ or PARTIAL. Dates are days in the tenant's zone.
- The session DTO carries `tokenLogEnabled`; Security mounts the section only when it is true.
- Copy, plain and short (`frontend/src/lib/tokenLog.ts`): the intro "From Google's token log, the 30 days before this scan: apps
  people in your domain asked to use, and apps people gave or removed access to. Radar never keeps or shows who asked, and
  changes no app access." (ruling 834), then "From {start} to {end}, the day of this scan."; under the requests, "Radar cannot see whether a request was answered. To answer one, open Security, then Access
  and data control, then API controls in the Admin console, and look under Apps pending review."; under the changes, "This
  shows changes, not which apps are in use: Google's log of each app's calls exists only on some Enterprise and Education
  editions, and Radar does not read it." Light and dark through theme tokens only.

## 6. Isolation, the flag

- `TokenLogStage.run(tenant, job, client)`, after the security reads and before the Drive read, in its own try/catch with
  `stillInFlight` before it and `recordUnavailable("TOKEN_LOG_STAGE_ERROR")` on a throw. It writes only its two tables; nothing
  in dormancy, pricing or the totals reads them.
- `licencereclaim.token-log.enabled` (`TOKEN_LOG_ENABLED`, default **false**), through `FeatureGates.tokenLog(tenant)`,
  `docker-compose.yml` and the ECS template. Off: the stage is not entered, nothing is asked of Google, no row is written,
  the endpoint answers OFF, and every other endpoint answers as before (the session gains one `false` field).
- **Rolling back past this release needs no SQL** (ruling 818): the older build never reads V49's tables, they cascade with
  `scan_job` and `tenant`, and no shared table or enum gains a value. `deploy.sh` needs no new hint.

## 7. Tests

`TokenLogEvidenceTest` (whitelist, ordinals, keys without a qualifier, masked app names, no address or scope in the rebuilt
body), `HttpGoogleWorkspaceClientTokenTest` (order, mask, window, caps, budget, every failure path), `TokenLogAggregatorTest`
(and the view's states), `TokenLogStageTest` (states as stored, isolation, flag-off parity), `TokenLogRepositoryTest` (save, cap,
cleanup, retention, and V49 applied on a V48 schema with every check), `TokenLogControllerTest` (each state, per-part unattributed
counts, tenant scope, 409), `TokenLogOffTest` (no row, OFF, session false), `TokenLogPrivacyTest` (canary addresses, scope, IP and
an address in an app name reach no table, evidence row, log line at TRACE or answer), `FeatureGatesTest`, the frontend section in
each state, and E2E step 16 flag on and off.

## 8. Live checks before the flag goes on (the owner's, in the APIs Explorer, on the owner's tenant)

1. `activities.list` `userKey=all`, `applicationName=token`, `eventName=authorize`, 30 days: answers 200 on Business Starter
   (the gate); note `id.time`'s format and whether `client_id` and `app_name` are set.
2. Same with `eventName=request`: 200 (empty is fine). Then, from a test user, request an unconfigured app and check the
   event a couple of hours later: who is `actor.email`, is `requester_email` set.
3. Same with `eventName=revoke` after removing a test app's access in the Admin console: who is the actor.
4. Whether `authorize` lists Google's own clients (phones, Drive for desktop): if it floods the table, a ruling decides a filter.
5. (ruling 829) With `eventName=request` on a domain that never used the request flow: 200 empty, or 400/404? Either reads right
   now, but a 400 means the "Apps people asked for" part will always say it could not be read.
6. (ruling 828) Whether every token item carries `id.uniqueQualifier`. If some do not, check that no page repeats an item.
7. (ruling 827) Whether any `app_name` holds an address (a service account or a script). If so, it is shown masked.
8. The answers become rulings; only then `TOKEN_LOG_ENABLED=true` in the instance's `.env`.

## Decided against

- Reading `activity` (ruling 802), `deny` (ruling 803).
- A finding or REVIEW for requests (ruling 813): Google already lists requests by count under Apps pending review; a card
  would repeat it, and a new finding kind would need a rollback runbook. Reconsider after the live checks show real volume.
- Storing who asked (ruling 811).
- Joining to the customer report's list (ruling 812).
