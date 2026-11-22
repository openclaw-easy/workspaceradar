# Groups open to the internet or to outside members (2026-11-21)

Research item #20 of `reports/Competitor feature gap analysis.md` ("Later" wave 2). Branch `groups-audit-2026-11`. Design decisions
are delegated; the bar is robustness and correctness. Rulings 950 to 999 in `docs/decisions/2026-11-21-groups-audit-rulings.md`.
Nothing deploys without the owner, and nothing runs on production traffic before Google has verified the two scopes, except on the
owner's own domain through the preview list (for the film).

**What changes for an admin who does nothing:** nothing. The flag is off by default; with it on, the Connect screen, the first
consent and the savings figure are unchanged (Rule 4). The two scopes are asked only when the admin presses "Allow in Google" in
Security's "Groups".

## 1. Google's documentation this rests on (fetched 2026-11-21)

| Fact | Where |
|---|---|
| `GET https://admin.googleapis.com/admin/directory/v1/groups`; `customer` (`my_customer` works) or `domain`; `maxResults` max 200; `pageToken`; response `groups[]`, `nextPageToken`; scopes include `admin.directory.group.readonly` | [groups.list](https://developers.google.com/workspace/admin/directory/reference/rest/v1/groups/list) |
| Group: `id`, `email`, `name`, `directMembersCount` (a string of an int64), `adminCreated`, `aliases`, `description` | [Group resource](https://developers.google.com/workspace/admin/directory/reference/rest/v1/groups) |
| `GET .../groups/{groupKey}/members`; `maxResults` max 200; `roles` filter; `includeDerivedMembership` default false; scopes include `admin.directory.group.readonly` | [members.list](https://developers.google.com/workspace/admin/directory/reference/rest/v1/members/list) |
| Member: `id`, `email`, `role` (`OWNER`, `MANAGER`, `MEMBER`), `type` (`CUSTOMER` = all users in the domain, no email; `EXTERNAL` "not currently used"; `GROUP`; `USER`), `status` | [Member resource](https://developers.google.com/workspace/admin/directory/reference/rest/v1/members) |
| `GET https://www.googleapis.com/groups/v1/groups/{groupUniqueId}` (the group's address); scope `apps.groups.settings` only (no read-only variant) | [groups.get](https://developers.google.com/workspace/admin/groups-settings/v1/reference/groups/get) |
| `whoCanJoin`: `ANYONE_CAN_JOIN`, `ALL_IN_DOMAIN_CAN_JOIN`, `INVITED_CAN_JOIN`, `CAN_REQUEST_TO_JOIN`; `whoCanViewGroup`: `ANYONE_CAN_VIEW`, `ALL_IN_DOMAIN_CAN_VIEW`, `ALL_MEMBERS_CAN_VIEW`, `ALL_MANAGERS_CAN_VIEW` (Atom also `ALL_OWNERS_CAN_VIEW`); `whoCanViewMembership`: `ALL_IN_DOMAIN_CAN_VIEW`, `ALL_MEMBERS_CAN_VIEW`, `ALL_MANAGERS_CAN_VIEW`; `whoCanPostMessage`: `NONE_CAN_POST`, `ALL_MANAGERS_CAN_POST`, `ALL_MEMBERS_CAN_POST`, `ALL_OWNERS_CAN_POST`, `ALL_IN_DOMAIN_CAN_POST`, `ANYONE_CAN_POST`; `allowExternalMembers`: the strings `"true"` / `"false"`; methods `get`, `update`, `patch` | [Groups resource](https://developers.google.com/workspace/admin/groups-settings/v1/reference/groups) |
| Groups Settings API: 100,000 queries a day (per project); 403 for a quota, 503 retried with backoff; the Directory API must be on | [Groups Settings limits](https://developers.google.com/workspace/admin/groups-settings/limits) |
| Directory API: 2,400 queries a minute per user per project (403 `userRateLimitExceeded`); groups and members pages default and max 200 | [Directory limits](https://developers.google.com/workspace/admin/directory/v1/limits) |

The live payload is unseen. Every value is parsed defensively (ruling 958) and the stub (§7) serves the documented shapes.

## 2. The read (`HttpGoogleWorkspaceClient.getGroupsAudit`, `GroupsRead`)

1. `groups.list?customer=my_customer&maxResults=200&fields=nextPageToken,groups(id,email,name,directMembersCount)`, at most 25 pages
   (5,000 groups; ruling 953). A cut list is `PAGE_CAP` and "at least M".
2. The first 200 groups by address (ruling 953): for each, `groups.get` at `/groups/v1/groups/{email}?alt=json&fields=email,
   whoCanJoin,whoCanViewGroup,whoCanViewMembership,whoCanPostMessage,allowExternalMembers`, only when `apps.groups.settings` is on
   this scan's token. `alt=json` because the API's older default is Atom.
3. The same groups' direct members: `members.list?maxResults=200&fields=nextPageToken,members(id,email,role,type)`, at most
   5 pages a group (1,000 members) and 300 pages in all (ruling 953). No `includeDerivedMembership` (ruling 974). Steps 2 and 3 run
   group by group (fix wave, ruling 979), and one call's retries wait at most 5 s in all.

Every request is a GET (ruling 951). The whole read stops starting requests after 120 s (`GroupsRead.BUDGET`, ruling 954). A 401,
a 403 naming the scope (`SCOPE_INSUFFICIENT`, a token minted before the grant) or a disabled API (`SERVICE_DISABLED`, logged as our
own error), the budget or a spent retry stops every later request of the same kind; the members are still read when the settings
fail (ruling 955). A 400/404 on one group is that group's part unread; a settings answer without both `whoCanJoin` and `whoCanViewGroup` in the
documented shape is that group's settings unread (ruling 980). Each member is reduced inside the client to its id (memory only, for
the seat match), role, type and the domain of its address (ruling 957, 985); every listed group's id and domain are kept in memory to
tell our own member groups from outside ones (ruling 984). The recorded `members.list` body is rebuilt to role, type and domain; every
error body to its code, status and reasons (`DriveSharingEvidence.errorBody`).

## 3. Storage (V52, expand-only)

### 3.1 Tables

- `groups_audit_scan`: per scan, `list_status`, `settings_status`, `members_status` (each `READ`, `PARTIAL`, `NOT_GRANTED`,
  `NOT_ENABLED`, `PERMISSION_DENIED`, `FAILED`), `reason` (codes), `groups_listed`, `list_complete`, `groups_examined`,
  `settings_read`, `members_read`, `members_partial`, `read_at`, `absent_groups` (addresses an open groups finding named that this
  scan's complete list no longer has, ruling 994).
- `groups_audit_group`: per examined group, its address and name (organisation data), Google's direct member count, the six
  setting values (null unless read; null for an unknown value), `members_read` (`READ`/`PARTIAL`/`UNREAD`), counts of members read,
  owners, owners who left, outside members, at most five outside domains (most members first, the rest counted; ruling 959) and the
  seat ids of suspended or archived users who are direct members (ruling 961).

**Never stored:** a member's address or id, an outside person in any form but a domain count, a group's description or aliases.
`GroupsAuditor` (pure) reduces the read; `GroupsAuditStage` saves it under the job's lock.

### 3.2 Retention

Both tables follow their scan: kept with it (12 months, the two latest complete scans always), cleared when a scan fails, deleted on
disconnect (ruling 969). The findings follow the agent's own retention.

### 3.3 Rolling back past this release

Turning `GROUPS_AUDIT_ENABLED` off and emptying `GROUPS_AUDIT_PREVIEW_CUSTOMER_IDS` is the first rollback and needs no SQL: the kinds
are then hidden. To start a build older than V52 after the audit ran, stop the app and run `infra/lightsail/rollback-groups-audit.sql`
first (`RollbackGroupsAuditTest`): an older build reads a finding's kind with `FindingKind.valueOf` and would throw on the three
groups kinds (ruling 968). `deploy.sh` prints the hint.

## 4. Findings and reviews

Three DOMAIN findings, no figure, Confidence HIGH (rulings 952, 961, 964-966), from `FindingProducers.groups`:

| Kind | Raised when | Details |
|---|---|---|
| `GROUP_OPEN_TO_INTERNET` | a group whose settings say `whoCanViewGroup=ANYONE_CAN_VIEW`, or `whoCanJoin=ANYONE_CAN_JOIN` **and** `allowExternalMembers="true"` (ruling 981) | up to 10 group addresses, the rest counted, all of them (up to 200), how many by join and by view, `atLeast`, `notRechecked` |
| `GROUP_OUTSIDE_MEMBERS` | a group with at least one outside member read (ruling 960) | groups as above, the outside member total, the top 5 domains, `atLeast` |
| `GROUP_OWNED_BY_LEAVERS` | a group whose members were read in full, with an owner, every owner a suspended or archived seat | groups as above, how many such accounts own them, `atLeast` |

Shown on Security, never a finding: anyone can post (contact addresses take outside mail by design), no owner (admin-managed groups
normally have none), leavers who are only members (they cannot sign in; the licence story is `SUSPENDED_STILL_LICENSED`).

**Unknown is never "fine" (ruling 963).** A read that examined every listed group and read that part of each in full
(`GroupsAuditScanRecord.settingsComplete`, `membersComplete`) decides a kind outright. **A partial read still decides the groups it
read in full (fix wave, ruling 978, `groups/GroupsFindings`):** a group the open finding names that was read clean is dropped, one not
read again is carried ("Radar could not check 1 of them again on this scan."), new ones are added, with `atLeast`; when nothing is left
to name, the finding resolves. Carry-over is bounded (ruling 994): a named group the complete list no longer has, or one unread for
more than 4 scans in a row, drops out with a plain line. A mixed finding's count says "in the groups Radar read this scan" (ruling 996).
"Anyone can join" with `allowExternalMembers` unreadable is settings not read (ruling 995). A part not read at all decides nothing, and the open review ends "This scan could not check these groups
again." (ruling 990). Anyone can join with outside members not allowed (or not said) is a neutral chip, never raised (ruling 981).

**Reviews (ruling 965):** one DOMAIN REVIEW per open, OPEN finding, linking `https://admin.google.com/ac/groups`, its text rewritten
each scan from the finding (`ProposalText.groups`): "2 groups let anyone on the internet join or read the conversations: forum@…,
ideas@…. Check each group's settings." No action exists: Radar never changes a group.

**Visibility (ruling 950):** with the gate off the three kinds and their reviews are hidden everywhere (`SettingsVisibility`), and come
back as they stand when it is on again.

**Briefing, Ask Radar, Home (ruling 967):** no new briefing part, Ask chip or Home line. The findings appear as chips and reviews on
Home like the settings kinds, link to `/security#groups`, and can be muted in Settings (only with the gate on).

## 5. Interface, flags and grant

### 5.1 `GET /api/v1/security/groups?jobId=`

401 without a session, 404 with the gate off or another tenant's scan, 409 on a failed scan; without `jobId`, the latest finished
scan. States: `OFFER` (no group scope held), `WAITING` (held, nothing read yet; the settings audit's waiting sentence), `READ`
(every listed group examined, the settings and the members read; settings not allowed is `PARTIAL`, ruling 977), `PARTIAL`, `REFUSED` (the list refused), `FAILED` (anything else, including the
Groups Settings API disabled in our project). With `missingScopes` and `grantUrl` when a grant would add a scope; `reviewIds` per
kind. Stored rows only.

### 5.2 Security's "Groups" (`GroupsAuditSection`, `id="groups"`)

After "Files shared outside your domain". One coverage sentence ("Radar looked at all 5 groups." / "Radar looked at the first 200 of
265 groups, by address. It read every member of 150 of them. The rest is unknown, not fine."), then the groups that need a look
first, ten at a time, each with plain chips ("Anyone on the internet can join", "Anyone can join (outside members not allowed)",
"Owned only by suspended or archived accounts", "2 outside members", "1 suspended or archived account still in it", "No owner",
"Anyone can send it mail", "Settings not read", "Not every member read"), the outside domains and the suspended or archived accounts'
own addresses. "See the reviews on Home" and "Open Groups in the Admin console". No button changes anything. "None of the groups
read is open …" only from a read of every part (ruling 977).

### 5.3 Flags and the grant

| Flag | Default | Gates |
|---|---|---|
| `GROUPS_AUDIT_ENABLED` (`licencereclaim.groups-audit.enabled`) | false | the offer, the `GROUPS_READ` grant, the stage's Google calls, the rows, the section, the three kinds and their reviews |
| `GROUPS_AUDIT_PREVIEW_CUSTOMER_IDS` (`licencereclaim.groups-audit.preview-customer-ids`) | empty | the same, for the listed Google customer ids only |

`FeatureGates.groupsAudit(tenant)` is the one answer (ruling 950). `/oauth2/grant?feature=GROUPS_READ` asks for `SENSITIVE` plus the
two scopes with `include_granted_scopes=true`; 404 while off. A grant that adds either scope starts a scan at once (as
`SECURITY_READ`); a grant made during a scan is read by one more scan when it ends (ruling 971). The return path is
`/security?grant=GROUPS_READ#groups`: only the groups section takes that notice, and the settings section never does (ruling 970).

**The offer says, before Google's screen:** "Google calls the settings permission "view and manage", because it has no read-only
version. Radar only reads them and changes nothing." `ArchitectureTest` pins it: only the read client names a Groups path, it holds
no mutating verb, only `OAuthScopes` names the two scopes, and the write package names no group (ruling 951).

## 6. Where it runs

`GroupsAuditStage` after the token log and before the Drive read, in its own try/catch (ruling 972): a failure is the whole read
`FAILED` (`GROUPS_AUDIT_STAGE_ERROR`), never a failed scan. Off for the tenant the stage is never entered: no credential read, no
request, no row (`GroupsAuditStageTest`'s parity test). Nothing in dormancy, pricing or the totals reads what it stores.

## 7. The e2e stub (`docs/E2E.md` step 19, `E2E_GROUPS_AUDIT`)

Five groups on `e2e.example`: `everyone@` (the whole domain, no owner), `public-forum@` (anyone can join and read), `partners@`
(three outside members at `partner.example` and `vendor.example`, and `leaver@` still in it), `old-project@` (owned only by
`leaver@`, `archived@` a member), `support@` (anyone can send mail), `staff-club@` (anyone can join, outside members not allowed). The stub answers only GETs on `/admin/directory/v1/groups`,
`.../groups/{id}/members` and `www.googleapis.com/groups/v1/groups/{email}` (`alt=json` required), each behind its scope, applies
`fields` masks (it serves descriptions, aliases and delivery settings the mask must drop). Scenarios: `groups-refused`,
`groups-settings-disabled`, `groups-flood` (260 more groups: "first 200 of 266"), `groups-forum-deleted` (the forum gone from the list), `groups-closed` (the forum invited-only, so the
next scan resolves the finding). `/__e2e/status`'s `groupsSecretStored` is true if an outside member's address or id is in any table,
or any address in the members evidence or the scan row.

## 8. Uncertain, and the live checks before switching on (owner's tenant, APIs Explorer, read only)

1. `groups.list` with `customer=my_customer` and the mask above answers 200 on Business Starter; `directMembersCount` is a string.
2. `groups.get` on one group with `alt=json` answers JSON with the six fields; `allowExternalMembers` is `"true"`/`"false"`. Set a
   test group to "anyone on the web can join" in the console: does `whoCanJoin` read `ANYONE_CAN_JOIN` even when the domain's Groups
   sharing setting forbids outside access (if so, the copy "let anyone on the internet" must say "the group's own setting"; ruling 976)?
   And with the group's own "allow members outside your organisation" off: does `whoCanJoin` still read `ANYONE_CAN_JOIN` with
   `allowExternalMembers` `"false"`, and can an outside account then join? Radar treats that combination as not open (ruling 981);
   if outsiders can join, the rule changes before the flag goes on.
3. `members.list` on a group with an outside member: its `type` is `USER` (not `EXTERNAL`), its `id` is present, its `email` its own.
4. A suspended user who owns a group: listed as `OWNER` with `status` `SUSPENDED` or `ACTIVE` (Radar does not rely on it).
5. Enable the Groups Settings API in the Cloud project first; without it check 2 answers 403 `accessNotConfigured`.

## 9. Google submission (to be consolidated into `docs/OAUTH-VERIFICATION.md` by the lead)

> **Consolidated 2026-11-22** into [`docs/OAUTH-VERIFICATION.md`](../../OAUTH-VERIFICATION.md), "Fourth submission", with the other three wave-2 features' scopes and one combined film; that section wins where this one differs.

**Scopes:** `https://www.googleapis.com/auth/admin.directory.group.readonly` and `https://www.googleapis.com/auth/apps.groups.settings`
(both sensitive; neither restricted). Requested incrementally from Security's "Groups", never at connect.

**Cloud Console:** enable the **Groups Settings API** (`groupssettings.googleapis.com`) in project `workspaceradar` (the Admin SDK API is
already on); add both scopes to the OAuth consent screen's data access list.

**Justification to paste:**

> WorkspaceRadar is a read-only audit agent for Google Workspace administrators. With admin.directory.group.readonly it lists the
> domain's groups (address, name, member count) and each group's direct members (role, type and the domain of each address) to show
> the administrator which groups have members outside the domain and which are owned only by suspended or archived users. With
> apps.groups.settings it calls only groups.get, to read six settings of each group (who can join, who can view the group and its
> membership, who can post, whether outside members are allowed), to show which groups anyone on the internet can join or read.
> Google offers no read-only scope for group settings; the app never calls groups.update or groups.patch, which a build-time test
> enforces, and the app's screen tells the administrator so before Google's consent screen. Member addresses are not stored: only
> counts and outside domains, and suspended users are matched to the administrator's own accounts. Both scopes are requested only
> when the administrator presses "Allow in Google" in the app's Security screen.

**Film (3-6 shots, the owner's domain via the preview list):**
1. Security, "Check your groups", the offer's sentence about "view and manage" in view; press "Allow in Google".
2. Google's consent screen showing both scopes; allow.
3. Back on Security: "Permission granted.", the scan running, then "Groups" filled: an open group's chip, a partner group's outside
   domain, a group owned by a suspended test user.
4. Home: the three reviews, "Review in the Admin console"; open one; the Admin console's Groups page opens.
5. In the Admin console, change the test group to invited-only (the admin's own change), rescan, the finding gone.

## 10. Privacy

`docs/DATA-INVENTORY.md`, the privacy policy (§3, §4) and the DPA (Annex 1) name the two scopes, the two tables, what the members
evidence keeps, the finding details and the retention, dated 2026-11-21 (re-date them if this ships later).

## Decided against

- **`includeDerivedMembership`** (nested members): one more page set per group for a rare case; an outside group as a member is
  counted as one outside member (ruling 974).
- **A Google write** ("make invited-only", "remove the outside member"): Rule 8 would allow it on approval, but `apps.groups.settings`
  writes are exactly what the admin is promised Radar never does; the review links the console instead.
- **Storing outside addresses** (or member ids): domains and counts answer the admin's question; an address would be an outside
  person's personal data with no seat to match.
- **`whoCanDiscoverGroup`, `whoCanContactOwner`, moderation settings:** not exposure to the internet in the sense the admin asked.
- **The Cloud Identity Groups API:** a different scope for the same facts; the Directory API is already enabled.
- **A finding for "no owner" or "anyone can post":** both are normal for admin-managed and contact groups (rulings 952, 964).
