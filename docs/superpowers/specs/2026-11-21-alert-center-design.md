# Google's alerts, from the Alert Center API (2026-11-21)

Research item #18 of `reports/Competitor feature gap analysis.md`, "Alert Center feed". Design decisions are the owner's delegation
to me; the bar is robustness and correctness, and where evidence or a scope is touched the conservative option wins. Branch
`alert-center-2026-11`. Rulings 900 to 936 of the range 900 to 949 (`docs/decisions/2026-11-21-alert-center-rulings.md`); amended by the final review's fix wave (rulings 923 to 932) and its re-review (933 to 936). Nothing deploys without the
owner, and the flag stays off until the live checks in §9.

**One new sensitive scope, asked incrementally from Security, never at connect: `https://www.googleapis.com/auth/apps.alerts`.**
Google offers no read-only variant and describes it as "See and delete your domain's alerts". Radar calls **only `alerts.list`**; a
build-time test (`ArchitectureTest`) fails on any path of a method that deletes, restores or changes an alert. No Google write is
added: the writes in `google/write/` are unchanged by this feature (three when written; the data transfer is the fourth). An optional read never fails a scan, unknown is never "no alerts", nothing here is
a use signal (Rule 2), and no savings figure moves.

## Google's documentation this rests on (fetched 2026-11-21)

| What | Where |
|---|---|
| `GET https://alertcenter.googleapis.com/v1beta1/alerts`; query `customerId` ("Inferred from the caller identity if not provided"), `pageSize` ("server picks an appropriate default"; no maximum stated), `pageToken`, `filter`, `orderBy` (`createTime asc`, `createTime desc`, `updateTime desc`); response `alerts[]`, `nextPageToken`; scope `https://www.googleapis.com/auth/apps.alerts` | [alerts.list](https://developers.google.com/workspace/admin/alertcenter/reference/rest/v1beta1/alerts/list) |
| Alert fields: `customerId`, `alertId`, `createTime`, `startTime`, `endTime` (absent: ongoing), `type`, `source`, `data` (typed by `@type`), `securityInvestigationToolLink`, `deleted` ("marked for deletion"), `metadata`, `updateTime`, `etag`. Methods: `list`, `get`, `delete`, `undelete`, `batchDelete`, `batchUndelete`, `getMetadata` | [Alert resource](https://developers.google.com/workspace/admin/alertcenter/reference/rest/v1beta1/alerts) |
| AlertMetadata: `status` (`NOT_STARTED`, `IN_PROGRESS`, `CLOSED`), `assignee` ("The email address of the user assigned"), `severity` ("defaults to an empty string if it can't be determined"; `HIGH`, `MEDIUM`, `LOW`), `updateTime`, `etag` | [AlertMetadata](https://developers.google.com/workspace/admin/alertcenter/reference/rest/v1beta1/alerts#AlertMetadata) |
| Filter fields `alertId`, `type`, `source`, `createTime`, `startTime`, `endTime`; timestamps RFC 3339; relational operators on timestamps only; `createTime >= "2018-04-05T00:00:00Z"` | [Filter fields](https://developers.google.com/workspace/admin/alertcenter/reference/filter-fields), [Query filters](https://developers.google.com/workspace/admin/alertcenter/guides/query-filters) |
| The 55 alert types by source (Google identity: Leaked password, Suspicious login, …; State Sponsored Attack; Mobile device management; Domain wide takeout; Gmail phishing; Data Loss Prevention; Security Center rules; Reporting Rule; User Changes; App Settings Changed; Sensitive Admin Action; Apps outage; Google Operations; MSA; Drive Counter Abuse; …). The page states no edition per type | [Alert types](https://developers.google.com/workspace/admin/alertcenter/reference/alert-types) |
| `apps.alerts`: "Read and write access to Alert Center API". **"To use the Alert Center API, you must use a service account and set up domain-wide delegation."** | [Choose scopes](https://developers.google.com/workspace/admin/alertcenter/guides/authorizing) |
| "The current version of this API (v1beta1) is available to all Google Workspace customers." | [Overview](https://developers.google.com/workspace/admin/alertcenter/guides) |
| Admin console: Menu, Security, Alert center (`admin.google.com/ac/ac`), "Requires having the Alert center administrator privilege"; statuses Not started, In progress, Closed; severity High, Medium, Low. Privileges "Full access", "View access"; Super Admin and Services Admin have full access. Alerts kept "approximately 10 years" | [Use the alert center](https://knowledge.workspace.google.com/admin/security/use-the-alert-center), [Grant access](https://knowledge.workspace.google.com/admin/security/grant-access-to-the-alert-center), [About](https://knowledge.workspace.google.com/admin/security/about-the-alert-center) |
| The alert center is in every edition; some features (VirusTotal) only in Business Plus and Enterprise; investigation only in Enterprise | [Product page](https://workspace.google.com/products/admin/alert-center/), [Workspace Updates 2021-02](https://workspaceupdates.googleblog.com/2021/02/new-alert-center-notifications-reporting-rules.html) |

**What the documentation does not settle** (each a live check, §9): **whether a user OAuth grant works at all** (Google's guide says a
service account with domain-wide delegation is required, ruling 901); the default and maximum `pageSize`; whether `fields=` is
honoured; whether `metadata` comes with `list`; a per-alert console URL; which types a Business edition ever raises.

## 1. What Radar shows, and what it does not claim

Security, **"Google's alerts"**, anchor `#google-alerts`, right after "Google-flagged sign-ins" (should-have #13). For the 30 days
before the scan, one row per alert type and source: how many, the highest severity Google gave, how many open (Not started, In
progress) and closed, the latest day. A one-line summary ("7 alerts, 3 of high severity, 4 still open."), the window's days, the
edition note, and "Open the alert center in the Admin console" (`https://admin.google.com/ac/ac`, ruling 914).

It never claims: **who or what** (an alert's `data` is never asked for: the console has it, ruling 908); "no alerts" from a read that
was refused, cut short, not granted or not made (§3); that Radar acts on an alert (it changes none, Rule 8).

## 2. The read

`GET {alertcenter}/v1beta1/alerts?pageSize=100&filter=createTime >= "{start}"&orderBy=createTime desc&fields={mask}`, following
`nextPageToken`. Constants in `google/AlertCenterRead.kt`.

- **Window: 30 days**, `start` = scan start − 30 days, re-read in full every scan, no cursor (ruling 904).
- **No `customerId`**: Google infers it from the caller (ruling 905).
- **Mask (rulings 903, 927):** `nextPageToken,alerts(alertId,createTime,type,source,deleted,metadata(status,severity))`.
  Never `data`, `securityInvestigationToolLink`, `metadata.assignee`, `etag`, `customerId`.
- **Caps:** 5 pages (500 alerts), 30 seconds (`AlertCenterRead.BUDGET`). Cut short: **PARTIAL**, counts "at least".
- **Failures (rulings 906, 924):** 401, or 403 `insufficientPermissions`/`ACCESS_TOKEN_SCOPE_INSUFFICIENT`: UNREAD `PERMISSION_DENIED` with the code (`HTTP_403:insufficientPermissions`); `NOT_GRANTED` is only the stage's "asked nothing". 403
  `SERVICE_DISABLED`/`accessNotConfigured`: UNREAD `API_DISABLED`. Any other 403 on the first page: **REFUSED**, status and reason code
  kept (`HTTP_403:forbidden`), never the message. 400/404 on the first page: NOT_READABLE. A later 403: PARTIAL `PERMISSION_DENIED`;
  a later 400/404: PARTIAL `HTTP_{s}`. Retries spent: `TRANSIENT_ERROR`. A repeated page token, a non-JSON body or an alert without a
  usable `alertId` or `createTime`: `UNREADABLE_RESPONSE`, cut there. The budgeted page fetch is the Drive and token reads'
  (`fetchLogPage`, now with the evidence's `api` named: `alertcenter`).

### 2.1 Per alert, in memory

`alertId` (`[A-Za-z0-9._-]{1,128}`), `type` and `source` (trimmed, any address masked `***@domain`, cut to 100, ruling 909; absent:
"Unnamed alert type" / "Unnamed source"), `createTime`, `metadata.status` and
`metadata.severity` only when one of Google's documented values (else unknown). `deleted: true` is skipped and counted (ruling 907).
The same `alertId` on two pages counts once. The stage keeps only alerts created inside the window, in case the filter was ignored.

## 3. Unknown is never "none"

| State | When | Section says |
|---|---|---|
| `OFF` | gate off | nothing; endpoint `{state: OFF}` |
| `OFFER` | `apps.alerts` not held now | the offer (§6) and the button |
| `WAITING` | the scan has not finished | "The scan is still running. Google's alerts appear when it finishes." |
| `NEXT_SCAN` | held now, but this scan's token did not carry it | "Radar has the permission and reads Google's alerts on the next scan." |
| `NOT_ALLOWED` | held, and Google refused it on this scan (ruling 924) | "Google did not accept Radar's permission to read the alerts on this scan (Google's answer: {code}), though it was given. Allow it again. …", with "Allow it again" |
| `READ` | every page read | the table, or "Google's alert center has no alerts for your domain from {start} to {end}." |
| `PARTIAL` | cut short | at the page cap "Google's alert center had more alerts than Radar reads in one scan, so each count is at least what is shown."; otherwise "Part of Google's alert list could not be read on this scan, so each count is at least what is shown." (ruling 929) |
| `REFUSED` | 403 on the first page | "Google did not let Radar read the alert center (Google's answer: {code}). The connected admin may not have the alert center privilege. Radar cannot say whether Google raised any alerts." |
| `NOT_READABLE` | 400/404 on the first page | "Google did not offer its alert list for your domain on this scan, … That does not mean there are no alerts." |
| `UNREAD` | API disabled, retries spent, unreadable, the stage threw | "Google's alert center could not be read on this scan, … That does not mean there are no alerts." |

Under every READ/PARTIAL table: "Some alert types, such as data loss prevention and your own rules, exist only on some editions,
so they never appear on others." (rulings 915, 932).

## 4. Storage (V51, expand-only) and privacy

- `alert_center_scan`: per scan, the state, a reason code, Google's refusal code, the window, pages, alerts kept, deleted skipped.
- `alert_center_alert`: per scan and alert, `alert_id`, `type`, `source`, `created_at`, `status`, `severity` (ruling 927).
  At most 500 a scan. Checks pin the id shape, text lengths and the documented enum values.
- **Never kept:** an alert's `data`, its assignee, its investigation link, an address, Google's error message. **No seat match**
  (ruling 908): the counts by type are what Radar adds; who is in the console, one click away.
- **Retention:** rows follow their scan (12 months, the per-scan rule), cleared with a FAILED scan, gone on disconnect. Evidence 30 days.
- **Evidence (Rule 9):** each page is one `scan_evidence` row, api `alertcenter`, endpoint `alerts.list`, rebuilt by
  `AlertCenterEvidence.rebuild` before `recordRaw`: per alert only the masked fields and `metadata(status,severity)`, plus
  `radarAlertsOnPage` and `radarHasNextPage`. An error body keeps code, status and reasons only.
- **Logs:** one INFO line per scan: state, reason, refusal code, pages, alerts, deleted; never an id, a type or a date.
- `docs/DATA-INVENTORY.md`, the privacy policy and the DPA gain the scope row, the two tables and the raw-response clause (2026-11-21).

## 5. Surfaces

### 5.1 Security
`GET /api/v1/scans/{jobId}/alert-center`: 401 without a session, 404 for another tenant's scan, 409 on a FAILED one. Groups only
for READ/PARTIAL. Rows ordered by severity, count, latest, type. Each row with an overlap marker (ruling 923): `ACCOUNT_WARNING`
("Also under Google's account warnings, with the account.") or `ADMIN_CHANGE` ("Also under admin changes, with who made it."), only
for a (source, type) in `AlertCenterRead.ACCOUNT_WARNINGS` / `ADMIN_CHANGES` whose audit-log names this scan's admin-log read read.

### 5.2 The weekly briefing (part `ALERT_CENTER`, after `DRIVE_SHARING`, before `PROPOSE`)
Counts only, template only (never the model's words). "New" = an alert id the previous finished scan's read did not see (after a read
cut short, not older than the oldest it saw; ruling 925); a first read, or one after a gap longer than the window, says "{n} alerts …
in the 30 days before this scan" (rulings 926, 932). Alerts marked as said elsewhere on this scan are left out (ruling 923), so a
leaked password is said once, under FLAGGED; an alert no other part reports, or whose log was not read, is counted. Verbatim: "In Google's alert center since {D}: {n} new alerts of {k} types, {h} of high severity. Open the alert center
in the Admin console for the details." ("at least" and "Part of the alert list could not be read on this scan, so there may be
more." when cut short). Alone it is the headline "Google's alerts on {domain}"; a change email's subject ends ": Google's alerts"; the
`CHANGES` routine sends on it; a week with it is never quiet. "Google's alert center was not available on this scan." under the
coverage note only when the scan before read the alerts. Not in the sample.

### 5.3 Home
`HomeDto.alertsLine`, the same lead, under "What changed", with "See Google's alerts" (`/security#google-alerts`), once.

### 5.4 Ask Radar
Not built (ruling 913).

## 6. Flags, grant and preview

| Flag | Default | Gates |
|---|---|---|
| `ALERT_CENTER_ENABLED` (`licencereclaim.alert-center.enabled`) | false | the offer, the `ALERT_CENTER` grant, the stage's request, the section, the briefing part, Home's line |
| `ALERT_CENTER_PREVIEW_CUSTOMER_IDS` (`licencereclaim.alert-center.preview-customer-ids`) | empty | the same, for the listed Google customer ids only |

`FeatureGates.alertCenter(tenant)`; `grantEnabled(t, ALERT_CENTER)` follows it, so `/oauth2/grant?feature=ALERT_CENTER` is 404 when
off. `GrantFeature.ALERT_CENTER = [apps.alerts]`, asked with `SENSITIVE` and `include_granted_scopes=true`. A grant that adds the scope
starts a scan at once (ruling 918, the security reads' rule), and so does "Allow it again" after Google refused the read (ruling 933). A grant made during a scan is read by one more scan after it (ruling 919).
The button goes to `/oauth2/grant?feature=ALERT_CENTER&return=/security?grant=ALERT_CENTER#google-alerts`; the `?grant=` marker makes
only this section answer the return trip. Wired through `application.yml`, `infra/lightsail/docker-compose.yml`, the ECS template.

**The offer's words (ruling 917),** mirroring how Connect explains `apps.licensing` (CLAUDE.md §5 "Scope contrast"): "Google's
screen will say Radar can "See and delete your domain's alerts". Google has no permission that only reads alerts. Radar only reads
them: it never deletes, restores or changes an alert, and a check in how Radar is built stops any code that would."

**Off, byte-identical:** the stage is not entered (no token scope read, no request, no row); the endpoint says OFF; the session gains
`alertCenterEnabled: false`; Home gains a null field. `AlertCenterStageTest` pins full-scan parity (evidence, figures, verdicts).

## 7. Isolation and rollback

`AlertCenterStage.run` after the token log, before the Drive read, in its own try/catch, `stillInFlight` before it,
`recordUnavailable("ALERT_CENTER_STAGE_ERROR")` on a throw. Writes only its two tables.

### 7.3 Rolling back past this release
An older build reads a stored briefing's leads keyed by its own `BriefingPart`, which has no `ALERT_CENTER`: run
`infra/lightsail/rollback-alert-center.sql` first, app stopped (`RollbackAlertCenterTest`; hint in `deploy.sh`). Turning the flag off
is the first rollback and needs no SQL. V51's tables stay; no finding, proposal or routine kind is added.

## 8. Tests and the e2e stub

`AlertCenterEvidenceTest`, `HttpGoogleWorkspaceClientAlertTest` (request shape, paging, cap, budget, every failure path, rebuilt
evidence), `AlertCenterStageTest` (states as stored, window, NOT_GRANTED with no request, preview list, the stage throwing, flag-off
parity, the repository's cleaning), `AlertCenterControllerTest` (each state, groups, overlap, zones, tenant scope, 409),
`AlertCenterOffTest` (OFF, session false, grant 404, no row, no evidence), `AlertCenterBriefingReaderTest` (first look, news only
after the previous read, overlap left out, unread said once), `BriefingAlertsTest`, `RollbackAlertCenterTest`, `FeatureGatesTest`,
`OAuthScopeTest`, `TenantProvisionerTest`, `ArchitectureTest` (the alert guard and its synthetic offenders), the frontend section in
each state, `useGrantNotice`, `AgentLines`, `Security`.

**Stub (E2E step 18):** `alertcenter.googleapis.com` routed; only `GET /v1beta1/alerts` exists, anything else is unrecognised; it
checks the exact mask, order, page size, no `customerId`, the 30-day `createTime` window, and answers 403
`ACCESS_TOKEN_SCOPE_INSUFFICIENT` to a token without `apps.alerts`. Every alert carries canaries in `data`, its assignee and its
investigation link (`alertSecretStored` must stay false). Eight alerts (one deleted, one 40 days back), `scenario/next` adds a data
export; scenarios `alerts-refused`, `alerts-disabled`, `alerts-flood`. `E2E_ALERT_CENTER=false` for the flag-off walk.

## 9. Live checks before the flag goes on (the owner's, on the owner's tenant; read-only)

1. **The gate.** In the APIs Explorer on the [alerts.list page](https://developers.google.com/workspace/admin/alertcenter/reference/rest/v1beta1/alerts/list),
   signed in as the super admin (a user OAuth grant, as Radar's), no parameters: does it answer 200 (an empty `{}` is fine)? A 403
   saying a service account or delegation is needed means the feature cannot work as built: keep it off and record a ruling (901).
2. The same with `pageSize=100`, `filter=createTime >= "{30 days ago}Z"`, `orderBy=createTime desc` and the spec's `fields`: 200, and
   does `metadata` (status, severity) come back in the list? If not, a ruling decides whether status needs `getMetadata` (not built).
3. Note any alert's `type` and `source` strings exactly, and whether `severity` is ever empty.
4. Open one alert in the Admin console and note its address bar: if it is a stable `…/ac/ac/…/{alertId}` URL, a ruling may link each
   row; until then the section links the alert center list (ruling 914).
5. In Radar's Cloud project, enable the **Google Workspace Alert Center API** and add `apps.alerts` to the consent screen, then
   preview it with `ALERT_CENTER_PREVIEW_CUSTOMER_IDS={owner's customer id}`: grant from Security, watch one scan, compare the counts
   with the console's alert center for the same 30 days.
6. Only after Google verifies the scope: `ALERT_CENTER_ENABLED=true`.

## 10. Google submission

> **Consolidated 2026-11-22** into [`docs/OAUTH-VERIFICATION.md`](../../OAUTH-VERIFICATION.md), "Fourth submission", with the other three wave-2 features' scopes and one combined film; that section wins where this one differs.

- **Scope:** `https://www.googleapis.com/auth/apps.alerts` (sensitive; not on Google's restricted list). Asked incrementally from
  Security only, never on the first consent screen.
- **Cloud Console API to enable:** Google Workspace Alert Center API (`alertcenter.googleapis.com`).
- **Justification to paste:**
  > WorkspaceRadar shows a Google Workspace administrator the alerts Google's alert center raised for their own domain in the last
  > 30 days (for example a leaked password, a suspicious sign-in, a compromised device or a domain data export), counted by type with
  > their severity and status, on the app's Security page and as a count in the weekly email the administrator subscribes to. The app
  > calls only alerts.list, with a field mask that leaves out each alert's details and assignee; it stores each alert's identifier,
  > type, source, dates, status and severity, never the people or devices an alert names. It never deletes, restores or changes an
  > alert. Google offers no read-only scope for alerts, so apps.alerts is the narrowest one available. The permission is requested
  > only when the administrator presses "Allow Radar to read Google's alerts" on the Security page, never at sign-in.
- **Film (shot list):**
  1. Security in Radar, "Google's alerts" with the offer: the text quoting "See and delete your domain's alerts" and saying Radar only reads.
  2. Press the button; Google's consent screen showing the `apps.alerts` line; Continue.
  3. Back on Security after the scan: the table by type, severity, status, latest day; the summary line; the Enterprise note.
  4. Click "Open the alert center in the Admin console": the same alerts in Google's console.
  5. The weekly email (or Home's "What changed") with the counts-only alert line.

## Decided against

- `alerts.get`, `getMetadata` (ruling 902): the list carries what is shown; one call per alert would multiply requests.
- Reading `data` to match a seat (ruling 908).
- A finding, a REVIEW proposal, or a same-day alert email (ruling 912): Google already emails alerts to admins; Radar adds the weekly
  count and the type table, not a second alarm.
- Ask Radar (ruling 913).
- A per-alert console link (ruling 914) until live check 4.
- A service account with domain-wide delegation (ruling 901): it would need setup in the customer's console, against Rule 4.

## What is uncertain

Whether a user OAuth grant reaches the API at all (check 1, the gate); the page size Google accepts; whether `fields` and `metadata`
behave as documented on `list`; how many alerts a small Business domain sees (likely few: outages, MSA notices, suspicious logins).
