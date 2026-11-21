# Files made public or shared outside the domain, per owner, from Google's Drive log (2026-11-21)

Should-have #16 of the prioritized build list in `reports/Competitor feature gap analysis.md`: "Files made public or shared
outside, per owner, from the `drive` log, with no titles kept". Design decisions are the owner's delegation to me. The bar
is robustness, privacy and honesty, and where evidence is touched the conservative option wins. Branch
`drive-sharing-2026-11`. Nothing deploys without the owner, and nothing deploys before the live checks in §9.

**No new OAuth scope, no consent-screen change, never a Drive scope.** The read is the Reports API `activities.list` for
`applicationName=drive`, under `admin.reports.audit.readonly`. The app already holds that scope, and Google verified it on
2026-11-05. Drive content and Drive metadata scopes (`drive`, `drive.readonly`, `drive.metadata.readonly`) are restricted
and stay out (CLAUDE.md §3, Rule 1); `ArchitectureTest` gains a guard (§7.3). The owner approved reading more audit logs,
`drive` among them, under the held scope on 2026-11-19 (admin-log spec, header). The justification text saved with Google
is updated at the next scope request (§8), never now. No Google write: Radar never changes sharing, and
`ArchitectureTest`'s three writes stay as they are. An optional read never fails a scan, unknown is never "none", nothing
here is a use signal (Rule 2), and no savings figure moves.

**Why the log, when 11-05 said no.** The 11-05 findings spec rejected the customer Drive *usage* counters
(`num_owned_items_with_visibility_*`). Google describes them as items with a create, upload, untrash or ownership event,
and as net changes, so "3 files went public this week" was not something they could support (Rule 9). That spec named the
Drive *audit log* as the route that could say it, and held it back only because it was a fourth log beyond the saved
justification. The owner lifted that on 2026-11-19. The pain research ranked Drive visibility as the most-voiced admin
complaint. It ruled out a *current* file inventory, which needs the restricted `drive.metadata.readonly`. This spec builds
neither of those. It builds the change history, and says plainly that it is a history.

**Migration V48** (`V48__drive_sharing.sql`). Written as V47; the parallel #14 branch (scheduled actions) merged first and
took V47, and Flyway refuses two files of one version, so this branch renumbered its file to V48 at merge time. Likewise its
`docs/E2E.md` step is 15 (step 14 is scheduled actions). Rulings start at **650** (`docs/decisions/2026-11-21-drive-sharing-rulings.md`).

## Google's documentation this rests on (fetched 2026-11-21)

| What | Where |
|---|---|
| The `drive` events and their parameters. `acl_change` type: `change_document_visibility` ("Change in link sharing visibility of document"), `change_document_visibility_hierarchy_reconciled`, `change_document_access_scope` ("Change in link sharing access type of document"), `change_document_access_scope_hierarchy_reconciled`, `change_user_access` ("User Sharing Permissions Changed"), `change_user_access_hierarchy_reconciled`, `publish_change` ("Drive Publish Status Change"), `shared_drive_membership_change`. Common parameters: `doc_id`, `doc_title`, `doc_type`, `owner` (the owner's email; for a shared drive item, the shared drive's name), `owner_is_shared_drive`, `owner_shared_drive_id`, `shared_drive_id`, `primary_event`, `visibility`, `billable`, `is_encrypted`, `originating_app_id`, `actor_is_collaborator_account` | [Drive log events (API)](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/drive) |
| `visibility` / `old_visibility` values: `people_with_link`, `people_within_domain_with_link`, `private`, `public_in_the_domain`, `public_on_the_web`, `shared_externally` ("Shared with explicit users/groups external to the domain"), `shared_internally`, `unknown` | same |
| Link sharing `new_value` / `old_value`: `people_with_link` ("Anyone with the link on the web can access"), `people_within_domain_with_link`, `private`, `public_in_the_domain`, `public_on_the_web`. `target_domain`: "Optional. The domain for which the access scope was changed", with the alias `all` for every domain that has visibility into the document. `visibility_change`: `external` ("Overall visibility changed from internal to external"), `internal`, `none` | same |
| `change_user_access`: `target_user` is "the email address of the user or group whose access permissions were changed", or a domain name. `new_value` / `old_value`: `can_comment`, `can_edit`, `can_respond`, `can_view`, `can_view_published`, `none`, `organizer`, `owner`. `primary_event`: one access change event with `primary_event=true` "is created for each sharee" | same |
| `publish_change`: `new_publish_visibility` / `old_publish_visibility` `nobody`, `public_in_the_domain`, `public_on_the_web` ("Anyone on the web can view published document"), `unchanged`; `new_value` / `old_value` `auto`, `fixed`, `none` ("Unpublished"), `unchanged` | same |
| `shared_drive_membership_change`: `membership_change_type` `add_to_shared_drive`, `change_roles`, `re_share`, `remove_from_shared_drive`; `added_role` / `removed_role`; `target_user` | same |
| "The Drive activity report is only available for Google Workspace Business and Enterprise customers." `maxResults` default 1000. `startTime` older than 180 days is clamped. `filters` takes `==`, `<>`, `<`, `<=`, `>`, `>=`, one value per parameter. "An empty report is returned if the request's parameter doesn't belong to the `eventName`." No order is stated | [activities.list](https://developers.google.com/workspace/admin/reports/reference/rest/v1/activities/list) |
| Drive log events: lag "Near real time (couple of minutes)", data kept 6 months | [Data retention and lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times) |
| "Drive log events" ticked for Business Starter, Standard and Plus (footnote: "requires a business email address or a verified domain"); "Security dashboard reports" (the File exposure report's home) not ticked for any Business edition; a "Drive data protection insights report" ticked for all three | [Compare Business editions](https://knowledge.workspace.google.com/admin/getting-started/editions/compare-business-editions) |
| "Most Drive audit events are logged only for files owned by users with supported editions" (the page does not say which editions it means); a Drive item owned by a user in the organisation shared with an external user is logged; "data is marked Shared externally" even when external users in a group cannot reach the item | [Drive log events (Admin Help)](https://knowledge.workspace.google.com/admin/reports/drive-log-events) |
| Google's data protection insights report: Drive reports "updated quarterly", percentages and top data types, "don't include details about every file" | [DLP data protection insights reports](https://knowledge.workspace.google.com/admin/security/dlp-data-protection-insights-reports) |

**What the documentation does not settle** (each one is a live check in §9): whether the API returns the `drive` log on
Business Starter, and for files owned by Starter users; which events Google writes when a user switches a file from
"Restricted" to "Anyone with the link" (`change_document_visibility`, `change_document_access_scope`, or both), and what
`target_domain` is then; whether a second outside share on an already-external file logs `visibility_change` as `none`;
what `owner` holds for a shared drive item; the error Google returns to a domain or admin without the Drive log; and the
`id.time` format (RFC 3339 in the admin log, live 2026-11-19).

**Google's own answer, and why this still adds something.** The File exposure report sits in the security dashboard,
which no Business edition has. The data protection insights report is quarterly, gives percentages, and names nobody.
What a Business admin lacks is a weekly per-owner list of new public and outside sharing. That list is what this spec
builds.

## 1. What Radar shows, and what it does not claim

For the last 30 days, per file owner:

- files **made public on the web** (link sharing set to `public_on_the_web`);
- files **published to the web** (Docs, Sheets or Slides "Publish to the web");
- files **made shareable with anyone who has the link** (`people_with_link`);
- files **shared with people or domains outside the domain**, with the outside domains;
- for shared drives, **outside people added as members**, with their domains.

What it never claims, and the screens say so:

- **The current state.** The log records changes. A file shared before the window is not counted, and Radar cannot see
  whether a file counted here is still shared (that needs a restricted Drive scope). The one exception is a later
  narrowing that Radar has seen, which is shown as "since restricted again".
- **Anything the log does not record.** That covers files owned outside the domain, and groups with outside members
  unless Google marked the file `visibility_change = external`. Accounts whose edition Google does not log (§3.4) are not
  covered either.
- **"None" from a read that was refused, cut short, or silent for an edition** (§3).
- **A file's name, contents or id.** Radar never stores any of them (§4).

## 2. The read

### 2.1 Event names, one request each

As in the admin log: `activities/users/all/applications/drive?eventName=X`, one name per request (live 2026-11-19: a
list of names is a 400). Eight names, in this order, cheapest and most telling first, so that a flood in one cannot starve
the rest:

| # | Name | Used for |
|---|---|---|
| 1 | `publish_change` | PUBLISHED, and its reversal |
| 2 | `shared_drive_membership_change` | MEMBER_OUTSIDE |
| 3 | `change_document_visibility` | PUBLIC, LINK, OUTSIDE (a link scoped to another domain), and the reversal |
| 4 | `change_document_access_scope` | LINK or PUBLIC when a link is switched on (§2.4) |
| 5 | `change_user_access` | OUTSIDE |
| 6 | `change_document_visibility_hierarchy_reconciled` | as 3, through a parent folder |
| 7 | `change_document_access_scope_hierarchy_reconciled` | as 4, through a parent folder |
| 8 | `change_user_access_hierarchy_reconciled` | as 5, through a parent folder |

The names live in one table in code, `google/DriveLogEvents.kt`, with each name's parameter whitelist (§4.2). Nothing
outside that table is ever requested from the `drive` log, apart from the coverage probe (§3.4).

### 2.2 Window, paging, caps and the time budget

- **Window: 30 days.** `startTime` = scan start − 30 days, no `endTime`. Every scan reads its whole window again, with no
  cursor, so a failed scan leaves no gap (admin-log §1.2).
- `maxResults=1000`, a `PageCursor` as every listing, and
  `fields=nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value,boolValue,multiValue)))`.
  `ipAddress`, `ownerDomain`, `actor.profileId` and `resourceDetails` are never asked for. `doc_title` and `doc_id` still
  arrive, because a mask cannot select parameters by name. §4 handles them.
- **Caps:** at most **10 pages per name** and **40 pages per scan**, and the whole stage stops after **120 seconds**
  (`DriveSharingRead.BUDGET`). The Policy read's pacer pattern (`getPolicies(types, budget)`) is reused. A request is never
  started past the budget.
- **A cut-short name is PARTIAL, not unread.** This differs from the admin log, which throws away a name that needs more
  than 5 pages. A Drive event that Radar did read is Google's record of a change that happened, so counting it is true
  whatever else is missing. The counts become "at least", and absence is claimed for nothing the cut-off name covers. A
  name never started, because the budget or the page total ran out, is UNREAD (`TIME_BUDGET`, `PAGE_CAP`).
- **Failures per name, the ruling 193 pattern:** a 401, or a 403 whose reason is `insufficientPermissions` or
  `ACCESS_TOKEN_SCOPE_INSUFFICIENT`, means the scope is not granted. Every remaining name is then UNREAD
  (`PERMISSION_DENIED`) without a request. Any other 403, or a 400/404 on the **first** name's first page, is
  **REFUSED**: Google's status and reason code are kept, never the message, and every name is unread without a request.
  The reason may be the edition, or a delegated admin without Drive reporting rights; §3.5 says both. A 400 or 404 on a
  later name is that name's NOT_READABLE. The first name that spends its retry budget makes every later name UNREAD
  (`TRANSIENT_ERROR`). An unparseable page ends that name: PARTIAL if pages were read before it, else UNREAD.
- **Cost:** 8 requests plus at most 9 probes per scan on a quiet SMB domain, weekly. Each page is one `scan_evidence` row
  (§4.3).

### 2.3 Who owns what

Matching follows the admin log's rule: lower-cased, against the tenant's `seat` rows (`SeatRepository.emails`), and an
address held by two seats counts as no match.

| `owner` and `owner_is_shared_drive` | Owner kind | Row key |
|---|---|---|
| `owner_is_shared_drive = true` | `SHARED_DRIVE` | the **actor's** seat (who changed the sharing), else null. The shared drive's name is never kept |
| an address in the tenant's own domains that matches a seat | `SEAT` | that seat |
| an address in the tenant's own domains with no seat, or no owner given | `UNMATCHED` | one row for all of them; the address is never kept |
| an address outside the tenant's own domains | none | not counted (`outside_owner_events` + 1). It is someone else's file |

**Own domains** are the primary domain plus the domains of every seat address, as ruling 456's `ownDomains`. A domain
alias that no seat address uses would be read as outside; ruling 657 records what that costs.

### 2.4 Classifying an event

Each event of a requested name is classified in memory. "Outside" means a domain not in own domains.

| Event | Condition | Kind, and the outside domain kept |
|---|---|---|
| `change_document_visibility` (and `_hierarchy_reconciled`) | `new_value = public_on_the_web` | PUBLIC |
| same | `new_value = people_with_link` | LINK |
| same | `new_value` in (`public_in_the_domain`, `people_within_domain_with_link`) and `target_domain` is an outside domain (not `all`) | OUTSIDE, `target_domain` |
| same | `new_value = private`, or an in-domain value with an own, `all` or missing `target_domain`, unless the event's `visibility` is `people_with_link` or `public_on_the_web` (the file is still open: not counted; amended 2026-11-21, ruling 748) | NARROWED_LINK |
| `change_document_access_scope` (and `_hr`) | `old_value = none`, `new_value ≠ none`, `visibility` = `public_on_the_web` / `people_with_link` | PUBLIC / LINK |
| same | `old_value = none`, `new_value ≠ none`, `target_domain` an outside domain (not `all`) | OUTSIDE, `target_domain` |
| same | anything else | not counted |
| `change_user_access` (and `_hr`) | `new_value ≠ none` and `target_user`'s domain (an address's domain, or a bare domain) is outside | OUTSIDE, that domain |
| same | `new_value ≠ none`, target own or unparseable, and `visibility_change = external` | OUTSIDE, no domain (Google says the file became external, for example through a group) |
| same | anything else (internal sharing, removals) | not counted |
| `publish_change` | `new_publish_visibility = public_on_the_web` | PUBLISHED |
| same | `new_value = none`, or `new_publish_visibility` in (`nobody`, `public_in_the_domain`) | NARROWED_PUBLISH |
| `shared_drive_membership_change` | `membership_change_type` in (`add_to_shared_drive`, `change_roles`, `re_share`), `added_role ≠ none`, `target_user` outside | MEMBER_OUTSIDE, that domain |
| same | anything else | not counted |

- **A file counts once per kind per owner.** Counting uses `doc_id` held in memory for the length of the stage, never
  beyond it (§4.1). Several events about one file, such as one `change_user_access` per sharee, or an access-scope event
  beside a visibility event, count as one file.
- **Through a folder:** a file whose counted events in the window all come from `_hierarchy_reconciled` names is counted
  in `via_folder` too. **Folders:** exposed files with `doc_type = folder`.
- **Since restricted again:** for PUBLIC, LINK and PUBLISHED, a file whose latest link or publish event that Radar read in
  the window is a NARROWED one, later than its exposure, is counted in `restricted_again`. It still counts in its kind,
  since it *was* made public. Only the finding leaves it out.
- **Outside members:** counted per distinct outside address, held in memory only, per row; their domains are kept.
- An event with no `doc_id` (other than a membership change) is counted as its own file. Each Google event (its key)
  counts once.
- **Automated actors** (`callerType ≠ USER`) are counted like people: a script that makes a file public has made it public.

### 2.5 "New on S", for the briefing

As the admin log's definition (admin-log §2.1), computed by the stage at scan time, because events are not stored (§4.1).
P is the latest earlier scan, not FAILED, whose Drive read was fetched. An event is **new on S** when it occurred after
P's `window_end`, or in the hour before it and its key is not in P's `boundary_keys`. Those are Google's event keys
(`{id.time}|{id.uniqueQualifier}|{name}|{index}`) for events P read in its last hour, at most 1,000. If P's boundary was
over the cap, `boundary_complete = false`, and S counts only events after P's `window_end`: a late-landing event in that
hour could then be missed by the briefing, but never counted twice. A name that P did not read (UNREAD or NOT_READABLE)
falls back, for that name, to "the 7 days before S's `window_end`", as does S without any P (first look). The stage
stores S's tenant-wide new counts in `drive_sharing_scan.news` (§4.1). `news.since`, the earliest start used, is never before
S's own `window_start` (amended 2026-11-21, ruling 755: a P older than 30 days would date "since" before anything S read).

## 3. Unknown is never "none"

### 3.1 Scan states

| State | When | Effect |
|---|---|---|
| `READ` | every name read in full | counts are exact for what the log records |
| `PARTIAL` | at least one name PARTIAL, UNREAD or NOT_READABLE, and at least one page read | counts are "at least"; absence claimed only for kinds whose names were all read |
| `REFUSED` | the first name refused (§2.2) | nothing shown but the refusal sentence |
| `UNREAD` | scope not granted, outage before any page, or the stage threw (`DRIVE_SHARING_STAGE_ERROR`) | nothing claimed |
| `OFF` | `DRIVE_SHARING_ENABLED` false (§7.2): no row is written | the section, part, chip and kind do not exist |

### 3.2 Kinds and the names they need

A kind's count is **complete** only when every name it rests on was READ:

- PUBLIC and LINK need names 3, 4, 6 and 7.
- PUBLISHED needs name 1.
- OUTSIDE needs 3 to 8.
- MEMBER_OUTSIDE needs 2.

The finding (§6.1) uses PUBLIC, LINK and PUBLISHED, so it needs names 1, 3, 4, 6 and 7.

### 3.3 Cut short

A PARTIAL name's events are counted. The screens and the email say "at least" and name what could not be finished, in
words ("sharing with people outside your domain", "changes through folders", …), never Google's event names.

### 3.4 Edition coverage: the probe

Google's own help says most Drive events are logged only for files owned by users with supported editions, and does not
say which editions those are. A tenant whose log is silent would therefore read as "nothing shared", which is exactly the
false "none" this spec must not produce. So, per Workspace SKU on the roster:

1. **LOGGED** when the main read saw at least one event, of any requested name, for a file owned by a seat on that SKU.
   That is positive evidence, and needs no request.
2. Otherwise, **probe** up to 3 seats on that SKU whose `drive:timestamp_last_active_usage` (already read for dormancy, in
   `seat_activity`) falls inside the window, latest first. The request is
   `activities/users/{email}/applications/drive?startTime={window start}&maxResults=100` with the §2.2 mask. Any event
   whose `owner` is that seat's own address and not a shared drive makes the SKU **LOGGED**. If all the probes answer
   without one, the SKU is **SILENT**: these accounts used Drive, but Google logged none of it.
3. **NO_SIGNAL** when no seat on the SKU used Drive in the window. Nothing can be tested, and nobody on that SKU used
   Drive, so "none seen" is stated with that reason.
4. **UNREAD** when a probe failed, or the budget or the at most **9 probes per scan** ran out.

The coverage verdict is per SKU, `{skuId: state}` in `drive_sharing_scan.coverage`. Owners on a SILENT or UNREAD SKU are
"not covered". Their absence is never "none", and an open finding of theirs stays open. So are roster accounts on no licence,
or on a SKU past the 40 the coverage column keeps: the stage counts them in `drive_sharing_scan.uncovered_seats`, and while
it is above zero Security and Ask never say "none", and say "{n} {account/accounts} could not be checked on this scan, since
{it holds/they hold} no licence Radar could check: files {it owns/they own} may have been shared without Radar seeing it."
(amended 2026-11-21, ruling 753). The probe's evidence keeps only
each event's `id.time` and a Radar flag `radarOwnFile` (§4.3). Its answers are never counted as sharing, even when one is
a sharing event: the main read already covers those.

### 3.5 What each place says

| Place | READ, nothing | PARTIAL | REFUSED | UNREAD | Some SKUs not covered |
|---|---|---|---|---|---|
| Security | "No files were made public, published or shared outside your domain in the last 30 days, as far as Google's Drive log shows." | "Google's Drive log had more sharing events than Radar reads in one scan, or part of it could not be read ({kinds}). The counts below are what Radar read: there may be more." | "Google did not return its Drive log for your domain (Google's answer: {status} {reason}). Your edition may not include it, or the connected admin may not be allowed to see Drive reports. Radar cannot say whether files were shared." | "Google's Drive log could not be read on this scan, so no sharing is shown. That does not mean there was none." | "Accounts on {SKU names} are not covered: Google's Drive log shows none of their own files' activity, though they used Drive. Files they own may have been shared without Radar seeing it." (UNREAD SKUs: "…could not be checked on this scan.") |
| Briefing | no part | the part + " Part of the Drive log could not be read on this scan, so there may be more." | no part. Under the coverage note: "Google's Drive log was not available on this scan.", only when the previous finished scan read it | as REFUSED | the part + " Google's Drive log shows nothing for accounts on {SKU names}, so their files are not counted." |
| Finding | resolves | stays open unless its kinds are complete | kind unavailable, open ones stay | as REFUSED | that owner's stays open |

## 4. Privacy: what is kept, and what never is

### 4.1 No file names, no file ids, no hashes, no events in the tables

- **`doc_title` is never stored or logged anywhere.** It does not reach a table, an evidence row, a log line, an
  exception message, a DTO or the model. It is dropped from the JSON tree before anything is recorded.
- **`doc_id` is never stored either: not raw, not hashed, not per tenant.** Two reasons, and the first is enough:
  1. **For a file shared with anyone who has the link, the id is the link.** Anyone holding
     `https://docs.google.com/document/d/{id}` can open it. A table of the ids of a customer's publicly-linked files is a
     table of working links to their exposed files. A leak of Radar's database must not hand those out.
  2. **Nothing needs a file's identity across scans.** Every scan re-reads its whole 30-day window, so distinct-file
     counts, "through a folder" and "since restricted again" are all computed in memory within one stage run. A keyed
     per-tenant hash (HMAC) would stop the link leak, but it would add a long-lived secret to manage, rotate and back up,
     for a join no feature makes. Ruling 540 chose a per-scan ordinal for the same reason.
- **Inside the stage** the ids live in a map for the length of `DriveSharingStage.run`, and in the evidence only as a
  per-scan ordinal, `radarFile: "f1"`, `"f2"`, … in first-seen order (§4.3). The ordinal shows which counted events
  concern one file within that scan's evidence, so a count can be checked against the evidence, and it cannot be joined
  across scans or to anything outside Radar.
- **No per-event table.** The admin log keeps events because the timeline and the leaver checklist list them. Here the
  product needs only per-owner counts and dates, so only those are kept (§4.4). `drive_sharing_scan.boundary_keys` holds
  Google's event keys for one hour of one scan. They carry no file, owner or target, and are cleared after 30 days.
- **Outside people:** only their **domain** is kept, never the local part. That covers sharees, shared drive members and
  outside actors. **Shared drive names**, which are free text a user typed, and shared drive ids are never kept.

### 4.2 Parameter whitelist (`DriveLogEvents`)

Read in memory: `owner`, `owner_is_shared_drive`, `doc_id` (memory only), `doc_type`, `visibility`, `old_visibility`,
`visibility_change`, `old_value`, `new_value`, `target_domain`, `target_user`, `new_publish_visibility`,
`old_publish_visibility`, `membership_change_type`, `added_role`, `removed_role`, `primary_event`. Never read: `doc_title`,
`shared_drive_id`, `owner_shared_drive_id`, `originating_app_id`, `billable`, `is_encrypted`,
`actor_is_collaborator_account`, and anything Google adds later.

### 4.3 Evidence (Rule 9), rebuilt before recording

Each page is one `scan_evidence` row, `reports` / `activities.list drive {eventName}`, built by
`DriveSharingEvidence.rebuild(body, name, fileRefs, ownDomains)` inside the client before `recordRaw`, as
`AdminLogEvidence.rebuild` is. Kept 30 days, as all evidence.

- **Only the events a count rests on are kept**: the classified ones (§2.4), NARROWED included. Internal shares and
  removals, the bulk of a page, are dropped. The page keeps `radarEventsOnPage` and `radarEventsKept` (keys Radar adds),
  so the evidence shows a page was read in full even when nothing on it counted.
- Per kept event: `id.time`, `id.uniqueQualifier`, `actor.callerType`, and `actor.email` verbatim when it is an own-domain
  address, else `***@domain`. Also `type`, `name`, and the §4.2 parameters with these changes: `owner` verbatim for an
  own-domain address, `"[shared drive]"` when `owner_is_shared_drive`, else `***@domain`; `target_user` as `***@domain` or
  the bare domain; `target_domain` as Google sent it; every value cut to 120 characters; `doc_id` replaced by `radarFile`.
  `doc_title` and every parameter off the whitelist are gone.
- The coverage probe's row keeps, per event, `id.time` and `radarOwnFile: true|false`, nothing else.
- **Why own-domain owner and actor addresses stay verbatim:** they are the customer's own accounts. Keeping them lets
  the per-owner count be traced to Google's answer, as the admin-log evidence keeps `USER_EMAIL` (ruling 239). After the
  30 days, the event's time, owner and name still let the admin find it in the Admin console's Drive log, where the title
  is.

### 4.4 Storage: V48, expand-only

```
drive_sharing_scan                   -- one row per scan, as admin_log_scan
  scan_job_id        uuid pk
  tenant_id          uuid not null → tenant on delete cascade
  fetched            boolean not null       -- false: REFUSED, UNREAD (whole read), or the stage threw
  unavailable_reason text                   -- PERMISSION_DENIED, REFUSED:HTTP_403:{reason}, DRIVE_SHARING_STAGE_ERROR, …; codes only
  window_start       timestamptz not null
  window_end         timestamptz not null
  read_events        text[] not null default '{}'
  partial_events     text[] not null default '{}'
  unread_events      text[] not null default '{}'
  not_readable_events text[] not null default '{}'
  events_seen        int not null default 0 check (events_seen >= 0)
  outside_owner_events int not null default 0 check (outside_owner_events >= 0)
  coverage           jsonb not null default '{}' check (octet_length(coverage::text) <= 2000)
  news               jsonb not null default '{}' check (octet_length(news::text) <= 1000)
  boundary_keys      text[] not null default '{}' check (cardinality(boundary_keys) <= 1000)
  boundary_complete  boolean not null default true
  uncovered_seats    int not null default 0 check (>= 0)  -- roster accounts on no licence or a SKU past the 40 kept (ruling 753)
  fk (tenant_id, scan_job_id) → scan_job (tenant_id, id) on delete cascade

drive_sharing_owner                  -- one row per owner with anything counted
  tenant_id          uuid not null → tenant on delete cascade
  scan_job_id        uuid not null
  owner_kind         text not null check in ('SEAT','SHARED_DRIVE','UNMATCHED')
  seat_id            uuid                    -- SEAT: the owner; SHARED_DRIVE: the actor if a seat; UNMATCHED: null
  public_files, link_files, published_files, outside_files, via_folder, folders, restricted_again, outside_members
                     int not null default 0, each check (>= 0)
  open_files         int not null default 0 check (>= 0)  -- distinct files open to anyone, not restricted again (ruling 700)
  open_via_folder, open_folders  int not null default 0, each check (>= 0)  -- via_folder and folders over open files (ruling 722)
  outside_file_domains text[] not null default '{}' check (cardinality(...) <= 10)  -- OUTSIDE: files shared with; sorted, each ≤ 253 chars
  more_file_domains    int not null default 0 check (>= 0)
  member_domains       text[] not null default '{}' check (cardinality(...) <= 10)  -- MEMBER_OUTSIDE: outside shared drive members' domains
  more_member_domains  int not null default 0 check (>= 0)   -- (amended 2026-11-21, ruling 726: the two were one list)
  first_at, last_at  timestamptz not null    -- earliest and latest counted event, restrictions included (ruling 747)
  open_first_at, open_last_at timestamptz      -- earliest and latest open-to-anyone event; both or neither (ruling 747)
  unique nulls not distinct (tenant_id, scan_job_id, owner_kind, seat_id)
  check ((owner_kind = 'SEAT') = (seat_id is not null) or owner_kind = 'SHARED_DRIVE')
  fk (tenant_id, scan_job_id) → scan_job (tenant_id, id) on delete cascade
  fk (tenant_id, seat_id) → seat (tenant_id, id) on delete cascade
  index (tenant_id, scan_job_id)
```

`news` holds `{since, firstLook, public, link, published, outside, outsideDomains, members, incomplete, notCovered}`:
tenant-wide distinct counts of files and outside domains new on S, and the SKU ids not covered. `DriveNews` is its Kotlin
type. Counts only.

### 4.5 Retention

- `drive_sharing_owner` rows are deleted **180 days** after their scan's `window_end` (`RetentionScheduler.pruneDriveSharing`,
  daily). That is never longer than Google keeps the log, and it matches the admin log.
- `drive_sharing_scan.boundary_keys` is emptied after **30 days**. The row itself, which holds states, counts and codes,
  follows its scan (12 months, as every per-scan table).
- Evidence: 30 days. Disconnecting deletes everything (cascade from `tenant`).
- `ScanFailureWriter`'s cleanup of a scan that failed while finishing deletes its `drive_sharing_scan` and
  `drive_sharing_owner` rows.

### 4.6 Logs

`DriveSharingStage` writes one INFO line per scan: each name's state, page count and counted events, the coverage states,
and the reason codes. It never logs an address, a domain, an id or a title. Parse errors never put Google's body into an
exception message (`DriveSharingPrivacyTest`, §9).

## 5. The Security screen

A section **"Files shared outside your domain"**, anchor `#drive-sharing`, after "Mail forwarded outside your domain"
(`ForwardingSection`). It reads `GET /api/v1/scans/{jobId}/drive-sharing`, with the Security screen's entitlement. The app
names people, as People does.

- Intro, verbatim: "From Google's Drive log: whose files were made public on the web, published to the web, made
  shareable with anyone who has the link, or shared with people outside your domain in the last 30 days. Radar never sees
  file names or contents, and changes no sharing."
- One row per owner, the most exposed first (PUBLIC + PUBLISHED + LINK, then OUTSIDE, then address):

| Column | Content |
|---|---|
| Owner | the seat's address; "Files in shared drives, changed by {actor address}" / "…changed by someone outside your domain or not named"; "Accounts Radar has no record of" |
| Public on the web | `public_files`, then `published_files` as "+{p} published" |
| Anyone with the link | `link_files` |
| Shared outside | `outside_files` and "with {domains}{ and {k} more}". `gmail.com` and `googlemail.com` read "gmail.com (personal Google accounts)" |
| When | "Changes from {first} to {last}" in the tenant's zone, "Changes on {day}" for one day: every change the row counts, restrictions included (amended 2026-11-21, rulings 747, 749) |

  Under a row, only when above zero: "{k} of them through a folder", "including {f} {folder/folders}: what is inside
  {it/them} is shared too", "{r} since restricted again", "Added {m} outside {person/people} to shared drives
  ({domains})".
- With PARTIAL, each count reads "at least {n}".
- The state sentences from §3.5.
- Under the list, always: "To find a file, open Reporting, then Audit and investigation, then Drive log events in the
  Admin console, and filter by the owner and the dates above: the file's name is there. The log shows sharing changes,
  not everything that is shared: a file shared before {window start} is not counted, files owned outside your domain are
  not counted, and sharing with one of your groups that has outside members counts only when Google marks the file as
  shared outside. Google keeps this log for 6 months; Radar reads the last 30 days."
- When the settings audit (V45) has an open `SETTING_DRIVE_PUBLIC_LINKS` for the tenant, one line links to it: "Your
  Drive settings allow sharing with anyone who has the link in some organisational units: see Settings above."
- Light and dark tokens only. Columns collapse at `xs` as `ActionsTab` does.

## 6. Finding, review, briefing, Home, Ask Radar

### 6.1 Finding `DRIVE_FILES_PUBLIC` (SEAT)

- **Raised** for a seat with an open-to-anyone exposure in the scan's 30-day view: as owner (`SEAT` row), or as the actor
  of a `SHARED_DRIVE` row. The test is `open_files > 0`: the distinct files open to anyone and not seen restricted again (amended
  2026-11-21, ruling 700; the per-kind columns count a file once per kind, so `public_files + published_files + link_files −
  restricted_again` could keep a file made public, then link-shared, then restricted counted as open).
  Confidence HIGH, since it is Google's log. Details: `public`, `published`, `link`, `restrictedAgain`, `viaFolder`,
  `folders`, `firstAt`, `lastAt`, `sharedDrive` (the seat is the actor of shared drive items), `atLeast`. `firstAt` and
  `lastAt` are the rows' `open_first_at` and `open_last_at`: the open-to-anyone changes the finding counts, not an outside
  share or a restriction on the same row (amended 2026-11-21, ruling 747).
- **OUTSIDE and MEMBER_OUTSIDE raise no finding.** Sharing a file with a client is normal work, and a card for each owner
  who did would bury the cards that save money. Security and the briefing show them.
- **Resolves** only on a scan where all of these hold: the read is READ or PARTIAL with the finding's names complete
  (§3.2); the seat's SKU is LOGGED or NO_SIGNAL; and the seat's exposure is zero. That happens 30 days after the last
  exposure, or once Radar saw every exposed file restricted again. REFUSED, UNREAD, or a SILENT or UNREAD SKU keeps it open
  (`unavailableKinds` for the whole read; a per-seat unknown set for coverage), as ruling 419 does for DNS.
- Updated in place while open: counts and dates follow the latest scan.

### 6.2 The review (`ProposalText.drivePublic`)

A `REVIEW`, `about = DRIVE_FILES_PUBLIC`, raised **once per finding** (`raisedReviewKeys`). It has no figure,
`Realisable.NONE`, and the console link `CONSOLE_HOME` (new in `ProposalRules`, `https://admin.google.com/`) until live check 10 confirms the Drive
log's path. There is no action: Radar never changes sharing. Verbatim:

> Google's Drive log showed that from {first} to {last} {this account | this account, in shared drives,} {bits}{ ({k} of
> them through a folder)}. Anyone with the link, or anyone on the web for a public or published file, can open {it/them}
> without signing in, unless {its/their} sharing was changed since in a way the log did not show.

(Amended 2026-11-21, ruling 723: dated by the changes, "on {day}" when first and last are one day, never "in the last 30
days", since the review is kept for weeks; {it/them} follows `open_files`. When the scan did not see the finding again
because its Drive read could not check the seat (the read cannot resolve the finding, or the seat is not covered; not when the
finding is kept open for another reason, ruling 751), add "This scan could not check this account's files again, so Radar
cannot say whether they are still open." ("…whether it is still open." for one file, ruling 750). The "unless" clause is
ruling 750. `{k}` is
`open_via_folder`, ruling 722.)

Bits are joined with ", " and " and ", each only when above zero: "made {n} {file/files} public on the web", "published
{p} to the web", "made {l} shareable with anyone who has the link". With `atLeast`, "at least" goes before each number.
Then:

> Radar never sees file names and changes no sharing. To find {it/them}, open Reporting, then Audit and investigation, then
> Drive log events in the Admin console, and filter by owner {address} from {first} to {last}. If a file should not be open
> to anyone, ask its owner to set its sharing to Restricted, or change it yourself from the log's results.

For shared drive items, "filter by owner" becomes "filter by actor". Add "{r} {was/were} restricted again since." when
`restrictedAgain > 0`. With an open `SETTING_DRIVE_PUBLIC_LINKS`, add: "Your Drive settings allow sharing with anyone who
has the link in some organisational units (Security, Settings)."

### 6.3 The briefing part `DRIVE_SHARING`

Template only, after `FLAGGED`: `NUMBER, DONE, CHANGES, ADMIN_LOG, FLAGGED, DRIVE_SHARING, PROPOSE, WATCH`. It is not in
`MODEL_PARTS`, so `BriefingValidator` is unchanged. `BriefingFacts.drive: BriefingDrive` is built from
`drive_sharing_scan.news`, defaulting to empty, so a message queued before reads as before. It carries **counts only**.
**The email names nobody and no outside domain**: a client's domain in an email is a business relationship.
`BriefingPrivacyTest` covers it.

> In Google's Drive log since {D}: {bits}.

On a first look: "In Google's Drive log in the 7 days before this scan: {bits}." Bits, in this order, each only when above
zero:

| Bit | Count |
|---|---|
| "{n} {file/files} made public on the web" | `public` |
| "{n} published to the web" | `published` |
| "{n} shared with anyone who has the link" | `link` |
| "{n} shared with people outside your domain{ ({d} {domain/domains})}" | `outside`, `outsideDomains` |
| "{m} outside {person/people} added to shared drives" | `members` |

Then the PARTIAL or not-covered sentence from §3.5. When this is the only part, the headline is "Files shared outside
{domain}". A week with the part is never quiet. The `CHANGES` routine's subject takes ": Drive sharing", as it takes
": admin changes". `stable()` clears it.

### 6.4 Home

The "What changed" card shows the `DRIVE_SHARING` lead from the same facts, with "See Drive sharing" linking to
`/security#drive-sharing`. `AgentController.LEAD_ORDER` appends `DRIVE_SHARING` after `FLAGGED`. A `DRIVE_FILES_PUBLIC`
chip: "{n} {person/people} with files open to anyone", which opens Security's section. Settings' mute list offers it.

### 6.5 Ask Radar: one chip, because it is cheap

`AskQuestion.DRIVE_SHARED_OUTSIDE(AskGroup.SECURITY)`, "Whose files were made public or shared outside the domain?". It
reads the same rows as §5, and needs no new query or model. Related: `FORWARDING_OUTSIDE`, and the other way round.

- ANSWERED: "{p} {person/people} made files public or shared them outside the domain in the last 30 days (Google's Drive
  log)." With no rows: "No files were made public or shared outside the domain in the last 30 days, as far as Google's
  Drive log shows." Items: one per row, with its counts in §5's words and the review's link when there is one.
- PARTIAL: the same with "at least", plus §3.5's PARTIAL or not-covered sentence. UNKNOWN on REFUSED or UNREAD, with §3.5's
  sentence. The step is "See Drive sharing" (SECURITY, `#drive-sharing`).

## 7. Isolation, the flag, the guard

### 7.1 The stage

`DriveSharingStage.run(tenant, job, client, roster, driveActive)` runs **last** in `ScanOrchestrator`, after
`SecurityReadStage`, because it is the longest. It has `stillInFlight` before it, its own try/catch, and
`recordUnavailable("DRIVE_SHARING_STAGE_ERROR")`. `driveActive` is this scan's `drive:timestamp_last_active_usage` per
seat, from `seat_activity`. The stage writes only its two tables. It never writes a verdict, a savings line or a price, and
nothing in the dormancy engine reads its tables: **a sharing change is never a use signal here** (Rule 2's usage report
already carries Drive use). The client method is `getDriveSharingEvents(start: Instant, budget: Duration, probeEmails: () ->
List<String>, ownDomains: Set<String>): DriveSharingListing` (the stage picks the probes after the main read, §3.4), optional, with a default that answers UNREAD
`NOT_SUPPORTED` and never throws, as `listAddOnAssignments`.

### 7.2 The flag

`licencereclaim.drive-sharing.enabled` (`DRIVE_SHARING_ENABLED`) defaults to **false** in code. It is turned on after
the §9 live checks pass. With it off, the stage does not run, no row is written, and the endpoint answers `{state:
"OFF"}`. The section, part, chip, Home chip and mute choice are absent, and the kind is never produced. A tenant's open
`DRIVE_FILES_PUBLIC` findings and reviews, which exist only if the flag was on before, are hidden as ruling 542 hides
settings kinds, never resolved. The gate is `FeatureGates.driveSharing(tenant)`, and the session DTO carries
`driveSharingEnabled` beside `securityReadsEnabled` (`SessionController`).

### 7.3 `ArchitectureTest`

It gains a guard: no source file names `googleapis.com/drive`, `drive.googleapis.com`, `driveactivity.googleapis.com`,
`drivelabels.googleapis.com` (amended 2026-11-21, ruling 756) or a scope ending in `/auth/drive`,
`/auth/drive.readonly`, `/auth/drive.metadata` or `/auth/drive.metadata.readonly`, and `OAuthScopes` holds no Drive scope.
That guards Rule 1 for this feature. The three Google writes are unchanged.

## 8. Privacy policy, DPA, data inventory, held justification

`docs/DATA-INVENTORY.md` gains the `drive` log under `admin.reports.audit.readonly`: the eight names, one per request, the
30-day window, the mask and the caps; the coverage probe (up to 9 users' own Drive events, for whether they are logged;
only the time and a yes/no are kept); `drive_sharing_scan` and `drive_sharing_owner` (per scan and per file owner, counts
of files made public, published, link-shared or shared outside, outside domains, first and last dates, by seat id; 180
days); the evidence rows (counted events only; owner and actor as the customer's own addresses; outside people as
`***@domain`; `radarFile` ordinals; no title, no file id; 30 days); and the never-stored list in §4.1. The privacy policy
§3/§4 and the DPA annex add, factually, dated the day the wording ships, as ruling 190 did:

> **Drive sharing.** From Google's Drive audit log, for the last 30 days: which of your accounts made files public on the
> web, published them, made them shareable with anyone who has the link, or shared them with people or domains outside
> your domain, and which outside people were added to shared drives. We keep, per file owner (or, for shared drives, the
> account that changed the sharing), how many files of each kind, the outside domains (never an outside person's address)
> and the first and last dates; kept 180 days. We never keep a file's name, contents or identifier, or a shared drive's
> name. To tell whether Google logs Drive activity for your edition, we look at a few accounts' own recent Drive events,
> keeping only their times and whether the file was their own. The raw responses keep only the events the counts rest on,
> without file names or identifiers, for 30 days.

Held for the next scope request in `docs/OAUTH-VERIFICATION.md`, beside the admin-log and hygiene wording. The owner's
2026-11-19 decision covers it, and nothing is saved in the console now. `admin.reports.audit.readonly`, after item (5):
"(6) the `drive` log's sharing events (link sharing changes, user sharing changes, publish to the web, shared drive
membership), each requested by name for the last 30 days, to show the administrator whose files were made public or shared
outside the domain; only counts per file owner, outside domains and dates are kept, never file names, identifiers or
contents, and a few users' own Drive events are read to tell whether the edition logs them."

`docs/FEATURES.md` §7 ("Content features") gains: "Sharing *history* is read from the Drive audit log under the held
audit scope (feature 24), with no Drive scope and no file names; a current sharing inventory still needs a restricted
scope." A new §24 describes the feature.

## 9. Testing, and the live checks that gate deploy

**Unit tests pin:**

- every row of §2.4, including the hierarchy names, `visibility_change = external` with an own group, `target_domain =
  all`, an own-domain sharee, a bare-domain `target_user` and an unparseable one;
- one file per kind per owner across several events; `via_folder`, folders, and restricted again (including a narrowing
  *before* the exposure, which does not count);
- owner kinds (shared drive by actor, unmatched, outside owner skipped, two seats on one address);
- the caps and budget: page 11 of a name → PARTIAL, page 41 of the scan → the rest UNREAD `PAGE_CAP`, a clock past 120 s
  → UNREAD `TIME_BUDGET`, no request started after;
- the failure classes of §2.2;
- coverage: LOGGED without a probe, SILENT, NO_SIGNAL, the 9-probe cap, a probe event on someone else's file is not
  LOGGED;
- "new on S" across the boundary, a capped boundary, a name P did not read, and a first look;
- each §3.5 sentence; the finding's raise, update and resolve paths, and every path that keeps it open;
- the review and briefing texts verbatim, and plurals;
- that the stage cannot change a savings figure or a verdict.

**`DriveSharingPrivacyTest`** (Review Focus 1): fixture events carry the canary title `CANARY-TITLE-7f3a` and the canary
id `CANARYDOCID7f3a0000000000000000000000000`. After a scan, neither appears in any table, any `scan_evidence` row,
captured logs at TRACE, any DTO, or the briefing facts. Neither does an outside sharee's local part, or a shared drive's
name (`CANARY-SHARED-DRIVE`).

**The e2e stub** gains `applications/drive`. It refuses any `eventName` outside the eight and any request without one,
except the coverage probe (`users/{email}/…`, the email a seat, `maxResults ≤ 100`). It applies the `fields` mask, checks
`startTime` against the 30-day window, pages at the request's `maxResults`, and puts the canaries on every event. Fixture
(days back, anchored as the admin log):

- `alice@` makes a doc public on the web (5);
- `alice@` makes a folder shareable with anyone who has the link (3), and two `_hierarchy_reconciled` children follow, one
  owned by `alice@` and one by `bob@`;
- `bob@` shares a sheet with `client@partner-outside.example` (10, `visibility_change external`) and a doc with
  `someone@gmail.com` (9);
- `bob@` shares a doc with `carol@` (8; internal, not counted);
- `carol@` publishes a doc to the web (12);
- `dave@` makes a file shareable with anyone who has the link (20) and restricted again (19);
- `admin@` adds `contractor@agency-outside.example` to the shared drive `CANARY-SHARED-DRIVE` (8), and `alice@` makes a
  file in it shareable with anyone who has the link (6);
- one event on a file owned by `owner@other-company.example` (not counted);
- one event 40 days back, which must never be requested.

`scenario/next` adds `bob@` making a file public (today), for the second scan's briefing line. Scenarios: `drive-refused`
(403 `forbidden` on the first name), `drive-flood` (`change_user_access` serves 12 pages: PARTIAL, the rest read),
`drive-silent` (every name and every probe answers no events, while the fixture's seats used Drive: SILENT, not covered,
no finding raised and none resolved), `drive-unknown-event` (400 on name 7: NOT_READABLE). `/__e2e/status` gains
`driveSecretStored`, true if a canary appears in any table or evidence row, and it must be false.

**`docs/E2E.md` step 15 (Drive sharing)**, on a fresh start with `DRIVE_SHARING_ENABLED=true` (`E2E_DRIVE_SHARING`,
unset or `true` on, as ruling 566):

- the stub log shows 8 drive requests, no request without `eventName`, and no probe (the main read saw Business Standard
  owners);
- Security's section shows `alice@` with 1 public and 2 anyone-with-the-link ("1 of them through a folder", "including 1
  folder"); `bob@` with 1 anyone-with-the-link (through the folder) and 2 shared outside "with gmail.com (personal Google
  accounts), partner-outside.example"; `carol@` "+1 published"; `dave@` 1 "since restricted again"; the shared drive row
  "changed by alice@" and "Added 1 outside person to shared drives (agency-outside.example)"; nothing for
  `other-company.example`;
- `DRIVE_FILES_PUBLIC` and its review for `alice@`, `bob@`, `carol@`, none for `dave@`, the texts verbatim;
- Ask's chip;
- the second scan's briefing line with `scenario/next`, and its absence on a third with nothing new;
- each scenario's sentence;
- the flag off (`E2E_DRIVE_SHARING=false`): no section, chip or request;
- `/__e2e/status` clean, `driveSecretStored` false.

**Checked live, on the owner's tenant, before deploy.** The stub proves our requests and parsing, not Google's answers.
The owner's tenant is Business Starter (`business_starter_2021`, live 2026-11-19), which is the edition question itself.
Use a new test document with a neutral title, owned by the owner's admin account, and undo every change afterwards. Run
the APIs Explorer under `admin.reports.audit.readonly`, read Google's answers, and copy no outside address anywhere.

1. **Gate.** `applicationName=drive` answers 200 on Business Starter, and the main names return events for a file the
   owner owns. If it answers a 400 or 403, record the status and reason code (§2.2's REFUSED). Then the feature ships
   only with REFUSED as the expected Starter state, and the owner decides whether it is worth shipping at all.
2. "Restricted" → "Anyone with the link": which of `change_document_visibility` and `change_document_access_scope`
   appear, with `new_value`, `old_value`, `target_domain` and `visibility`. Then back to Restricted: the narrowing values.
3. "Publish to the web" and stop publishing: `publish_change` with `new_publish_visibility`.
4. Share with an outside address the owner controls: `change_user_access`, `target_user`, `visibility_change`. Share the
   same file with a second outside address: is `visibility_change` `none`?
5. Share a folder holding one file: the `_hierarchy_reconciled` event for the child, and its `owner`.
6. A shared drive, if Starter has them (the owner checks): what `owner` holds for its items; then
   `shared_drive_membership_change` for an outside member.
7. The coverage probe's request, `users/{owner}/applications/drive`, returns the owner's own recent events.
8. `id.time` format, and `actor.callerType` for a console action.
9. That `doc_title` and `doc_id` arrive as parameters (`value`), as the redaction assumes.
10. The Admin console path to Drive log events, for `CONSOLE_HOME` → a deep link.
11. For later, not built: whether `filters=visibility_change==external` is honoured on `change_user_access`. That could
    cut the volume, but a filter Google ignored or refused would read as "none", so it waits for proof (ruling 679).

The owner's answers go into §9 "Checked live" and the rulings before the flag is turned on. Items 2 to 6 can change §2.4.
Where they do, the plan's build follows the live answer, and a ruling records it.

**Rollback after a scan on this release:**

`infra/lightsail/rollback-drive-sharing.sql`, run with the app stopped in one transaction (`psql -1`), safe to run twice and
tested as written by `RollbackDriveSharingTest` (amended 2026-11-21, ruling 754):

```sql
delete from agent_proposal where kind = 'REVIEW' and split_part(proposal_key, '|', 4) = 'DRIVE_FILES_PUBLIC';
delete from agent_finding where kind = 'DRIVE_FILES_PUBLIC';
delete from agent_briefing where text -> 'leads' -> 'DRIVE_SHARING' is not null;
```

V48's tables are unknown to the previous release, which never reads them. `agent_message.facts` with a `drive` field
parses, since unknown properties are ignored. V48 is not undone (expand-only). Turning the flag off is the first rollback
and needs no SQL.

## Decided against

- **Storing file ids, raw or hashed, or titles.** §4.1. A titled list would be more convenient for the admin. The console's
  Drive log has the titles and is one filter away.
- **A per-event table and a timeline.** The admin log has one; here the counts and dates answer the question, and every
  stored event would be one more record of a file.
- **A current sharing inventory** (who can see what now): it needs `drive.metadata.readonly`, restricted (Rule 1).
- **Findings for OUTSIDE and MEMBER_OUTSIDE sharing**: normal work, see §6.1.
- **Server-side `filters`** before live proof: a filter Google refuses to apply returns an empty report, which would read
  as "none".
- **Reading the whole `drive` log** (views, edits, downloads): it is a hundred times the volume, and Radar would hold a
  record of everyone's file use. A probe of a few users' own events, keeping only times, is all the coverage check needs.
- **The Drive log as a dormancy signal**: Rule 2's usage report already has Drive use, and the savings figure must not
  depend on a capped, budgeted read.
- **A leaver line** ("shared files outside before leaving") and an **outside-domain allowlist** in Settings: later, once
  admins use the section.
- **Model wording** for `DRIVE_SHARING`, and any name or outside domain in the email.
- **Changing sharing** (an "unshare" action): it needs a Drive write scope, restricted, and it is outside Rule 8's three
  writes.
