# Settings audit, admin roles, the archive action, and one bundled Google review (2026-11-20)

Must-have 8 of `reports/Competitor feature gap analysis.md`, plus the archive action it unblocks (row 4b). Design
decisions are delegated to me; the bar is robustness and correctness, and where dormancy, prices or evidence are touched
the conservative option wins. Branch `settings-audit-2026-11`. Nothing deploys without the owner, and nothing new runs
on production traffic before Google has verified its scope (Google's reply of 2026-11-03), except on the owner's own
domain for the film (§6.2).

**Decided by the owner on 2026-11-19:** new **sensitive** scopes are approved. Restricted (Gmail, Drive, Calendar content)
scopes are not, and none is added here. Every scope below is an Admin SDK or Cloud Identity scope; none is on Google's
restricted list ([restricted scopes](https://support.google.com/cloud/answer/13464325)).

**What changes for an admin who does nothing:** nothing. The Connect screen, the first consent and the savings figure are
unchanged (Rule 4). Each new scope is requested incrementally, from a signed-in session, only when the admin presses the
button that needs it, as `admin.directory.user` is today (`GoogleOAuthService.grantUrl`, `include_granted_scopes=true`).

Rulings continue the record at 369 (`docs/decisions/2026-11-20-settings-audit-rulings.md`).

## Google's documentation this rests on (fetched 2026-11-20)

| Fact | Where |
|---|---|
| `GET https://cloudidentity.googleapis.com/v1/policies`; `pageSize` default 50, max 100; `pageToken` must come with identical other parameters; `filter` is CEL: `setting.type.matches('^settings/gmail\\..*$')`, `customer == "customers/{id}"`, defaults to `customers/my_customer`, one customer at a time, `&&` `\|\|` and parentheses; scopes `cloud-identity.policies.readonly` or `cloud-identity.policies` | [policies.list](https://docs.cloud.google.com/identity/docs/reference/rest/v1/policies/list) |
| Policy: `name`, `customer`, `policyQuery` (`query` CEL, `orgUnit` "only set if there is a single value", `group` "empty string" when none, `sortOrder` "decimal … relative to all other policies with the same setting type", no duplicates), `setting` (`type`, `value`), `type` `SYSTEM` / `ADMIN`; licence clauses exist in queries | [Policy resource](https://docs.cloud.google.com/identity/docs/reference/rest/v1/policies) |
| "Only a super administrator can use the Cloud Identity Policy API"; it returns "the underlying source of truth policies where a value has been explicitly set", while the console shows a reduced value | [Policy API overview](https://docs.cloud.google.com/identity/docs/concepts/overview-policies) |
| How the effective value is found: drop policies without the setting, for an OU the user is not in, a group they are not in, a licence they do not hold; then the setting's reducer (Max: per field, the value from the greatest `sortOrder`; Merge concatenates arrays; List settings are not reduced). A field absent after reduction takes the documented default. `SYSTEM` policies' `name` and `sortOrder` format changed on 2026-09-01 (integer part minus 1) | [Policy API concepts](https://docs.cloud.google.com/identity/docs/concepts/policy-api-concepts) |
| Documented defaults used here: `gmail.auto_forwarding.enable_auto_forwarding` true; `drive_and_docs.external_sharing.external_sharing_mode` ALLOWED, `allow_publishing_files` true (and the other eight fields); `workspace_marketplace.apps_access_options.access_level` ALLOW_ALL (K12: ALLOW_NONE); `apps_allowlist.apps` []; `security.two_step_verification_enforcement.enforced_from` unset; `…_enrollment.allow_enrollment` true; `…_enforcement_factor.allowed_sign_in_factor_set` ALL. **No default is documented** for `gmail.imap_access`, `gmail.pop_access` or `api_controls.unconfigured_third_party_apps` | same |
| Setting types and fields: `gmail.auto_forwarding` (`enable_auto_forwarding`, `allowed_forwarding_destination` ANY_ADDRESS / INTERNAL_ADDRESSES); `gmail.imap_access` (`enable_imap_access`, `imap_access_restriction.allow_all_mail_clients`, `….allowed_oauth_mail_client_list`); `gmail.pop_access` (`enable_pop_access`); `api_controls.unconfigured_third_party_apps` (`access_level` UNSPECIFIED / BLOCK_ALL / ALLOW_SIGN_IN_ONLY); `drive_and_docs.external_sharing` (`external_sharing_mode` DISALLOWED / ALLOWLISTED_DOMAINS / ALLOWED, `allow_publishing_files`, …); `workspace_marketplace.apps_access_options` (`access_level` ALLOW_ALL / ALLOW_LISTED_APPS / ALLOW_NONE); `workspace_marketplace.apps_allowlist` (`apps[]` of `application_id`, `access` ALLOWED / BLOCKED); `security.two_step_verification_enrollment` (`allowEnrollment`), `…_enforcement` (`enforcedFrom`), `…_enforcement_factor` (`allowedSignInFactorSet` ALL / PASSKEY_ONLY / PASSKEY_PLUS_SECURITY_CODE / PASSKEY_PLUS_IP_BOUND_SECURITY_CODE / NO_TELEPHONY). The page writes some fields snake_case and the 2SV ones camelCase. None of these is "Mutate supported" | [Supported settings](https://docs.cloud.google.com/identity/docs/concepts/supported-policy-api-settings) |
| One query per second per Google Cloud project, and one per customer in total across projects; "Quota increase is not supported". The guide's sample uses a service account with domain-wide delegation | [Listing and getting policies](https://docs.cloud.google.com/identity/docs/how-to/list-get-policies) |
| Org units: `GET /admin/directory/v1/customer/{id}/orgunits`, `type` CHILDREN (default) / ALL / ALL_INCLUDING_PARENT ("the specified organizational unit (root if not specified)"); no paging parameters; scope `admin.directory.orgunit.readonly` | [orgunits.list](https://developers.google.com/workspace/admin/directory/reference/rest/v1/orgunits/list) |
| The user resource has `orgUnitPath` only, no org unit id; `archived` "Indicates if user is archived" (not marked output only); `isAdmin` super admin, `isDelegatedAdmin` delegated, both output only | [users](https://developers.google.com/workspace/admin/directory/reference/rest/v1/users) |
| Role assignments: `GET /admin/directory/v1/customer/{customer}/roleassignments`, `maxResults` (no max stated), `pageToken`, `roleId`, `userKey`, `includeIndirectRoleAssignments` (only with `userKey`); fields `roleAssignmentId`, `roleId`, `assignedTo` (user id, group id or service account uniqueId), `assigneeType` USER / GROUP, `scopeType` CUSTOMER / ORG_UNIT, `orgUnitId`, `condition` (Groups Editor/Reader only), `expirationDetails.expireTime`; scope `admin.directory.rolemanagement.readonly` | [roleAssignments](https://developers.google.com/workspace/admin/directory/reference/rest/v1/roleAssignments), [list](https://developers.google.com/workspace/admin/directory/reference/rest/v1/roleAssignments/list) |
| Roles: `roleId`, `roleName`, `roleDescription`, `rolePrivileges[]`, `isSystemRole`, `isSuperAdminRole` | [roles](https://developers.google.com/workspace/admin/directory/reference/rest/v1/roles) |
| Archiving: Business Starter to Enterprise Plus; needs an Archived User subscription unless the Subscriptions page lists none; suspended users can be archived; the active licence is free to reassign "within 24 hours"; add-ons stay; archived users cannot sign in and count toward pooled storage; unarchiving returns the user to their previous status and needs a free licence of their edition, else "the unarchiving process fails and the user remains archived"; API: `users.update` with `archived` | [Archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts) |

## 1. The settings audit (Cloud Identity Policy API)

### 1.1 Six checks, ten setting types, nothing else

| Check | Setting types read | Risky when (effective value for an OU) | Finding |
|---|---|---|---|
| `TWO_SV` | `security.two_step_verification_enforcement`, `…_enrollment`, `…_enforcement_factor` | `enforcedFrom` unset or after the scan, or `allowEnrollment` false. The factor set is shown, never judged | `SETTING_2SV_NOT_ENFORCED` |
| `AUTO_FORWARDING` | `gmail.auto_forwarding` | `enable_auto_forwarding` true and `allowed_forwarding_destination` ANY_ADDRESS | `SETTING_FORWARDING_OUTSIDE` |
| `MAIL_APPS` | `gmail.imap_access`, `gmail.pop_access` | Not risky on its own (§1.5) | `SETTING_MAIL_APPS_UNUSED` |
| `THIRD_PARTY_APPS` | `api_controls.unconfigured_third_party_apps` | Never in v1: shown only (ruling 382) | none |
| `DRIVE_SHARING` | `drive_and_docs.external_sharing` | `external_sharing_mode` ALLOWED and `allow_publishing_files` true | `SETTING_DRIVE_PUBLIC_LINKS` |
| `MARKETPLACE` | `workspace_marketplace.apps_access_options`, `…apps_allowlist` | `access_level` ALLOW_ALL | `SETTING_MARKETPLACE_ANY_APP` |

The ten names live in one table in code (`google/PolicySettings.kt`): type, check, field whitelist, documented defaults.
Nothing outside it is requested.

### 1.2 The read

- **Who reads:** the connected admin's own OAuth grant, never domain-wide delegation (ruling 369). Radar only connects
  a super admin, so the credential is one; if that account has since lost the role, Google answers 403 (§1.7).
- **Org units first:** one `orgunits.list` with `customerId=my_customer`, `type=ALL_INCLUDING_PARENT`,
  `fields=organizationUnits(orgUnitId,orgUnitPath,parentOrgUnitId)`; never `description` (free text). The root is the
  entry without a parent (path `/`). Ids are compared after stripping `id:` and `orgUnits/` (ruling 377). Without this
  read (scope refused or failed) the settings audit is UNKNOWN as a whole: Policy answers name org units by id, and the
  user resource carries only a path, so no policy could be placed (ruling 371).
- **Policies: one listing per setting type** (ruling 372): `pageSize=100`, `filter=setting.type.matches('^(settings/)?{type with dots escaped}$')`,
  `fields=nextPageToken,policies(name,policyQuery(orgUnit,group,query,sortOrder),setting(type,value),type)`, following
  `nextPageToken`, at most 5 pages per type (more is `TOO_MANY`: that type unread). `customer` is left to its default.
- **Pacing (ruling 373):** at least 1.1 s between two Policy requests, a 429 is retried by `GoogleRetry` honouring
  `Retry-After`, and the whole Policy read stops after 90 s: every type not finished is `unread` with `TIME_BUDGET`.
- **Failures, per type, the admin-log pattern:** 401/403 → every remaining type unread `PERMISSION_DENIED` without a
  request; 400/404 on a type's first page → `NOT_READABLE` (unknown, never "none"); the first type that spends its retry
  budget makes the rest `TRANSIENT_ERROR`; an unparseable page makes its type unread. A type's policies count only when
  all its pages were read. A 403 whose reason is `SERVICE_DISABLED`/`accessNotConfigured` is Radar's own misconfiguration
  (the Cloud Identity API not enabled in the project): logged at ERROR, shown to the admin as "could not read".
- **Cost:** 1 + 10 requests on a quiet domain, about 12 s, weekly. Each response is one `scan_evidence` row.

### 1.3 The effective value per org unit (`SettingsReducer`, pure)

For each check, each org unit O (path known), with A(O) = O and its ancestors up to the root:

1. **Base policies:** the policies of the check's types whose `policyQuery.group` is empty and whose `query` has no
   group or licence clause (`groups`/`licenses` not in the CEL text), and whose `orgUnit` is in A(O). Both `SYSTEM` and
   `ADMIN` policies count.
2. **Base value, per field:** from the base policy with the greatest `sortOrder` that carries the field (Max; arrays:
   Merge, concatenated). A field no policy carries takes the documented default (§ "documentation"), and is
   `UNKNOWN` where none is documented (ruling 375).
3. **Exceptions:** every policy with a group or licence clause whose `orgUnit` is in A(O) or empty. Each is laid over the
   base value and judged on its own. Radar never names the group (no group scope) and never evaluates the licence clause.
4. **Verdict:** the worst of the base and every exception, with RISKY > UNKNOWN > OK (ruling 374). So a group rule can
   make an OU risky ("for some people"), never safe. The verdict records its source: `POLICY`, `DEFAULT`, `EVIDENCE`
   (§1.4) or `NONE` (unknown).

Values are read whether Google writes the field camelCase or snake_case, normalised to snake_case (ruling 377).
`enforcedFrom` is compared to the scan's start. An Education SKU anywhere in the roster makes the Marketplace default
UNKNOWN (K12's default differs, ruling 386).

### 1.4 Evidence Radar already holds, used in the risky direction only (ruling 376)

- `AUTO_FORWARDING`: an open `MAIL_FORWARDED_OUTSIDE` finding on a seat in O proves forwarding outside is allowed there:
  an UNKNOWN or OK base becomes RISKY with source `EVIDENCE` ("{email} forwards mail to {domain} (Google's sign-in log)").
  An OK policy that the evidence contradicts is also shown as such: the evidence wins.
- `MAIL_APPS`: a seat in O whose IMAP or POP timestamp (`gmail:timestamp_last_imap/pop`) is inside the usage window
  proves that protocol is on in O. Absence of use never proves it off.

### 1.5 Findings and REVIEW proposals

One `DOMAIN` finding per kind, `details.orgUnits = [{path, activeUsers, viaException}]` for the risky OUs that hold at
least one active (not suspended, not archived) seat, cut to 20 OUs with a count of the rest. Raised when that list is
non-empty; resolved when the check was fully read on the scan and no such OU is risky. A scan on which any of the
check's types is unread, not readable or blocked neither raises nor resolves it (`FindingKind.SETTINGS_KINDS`, as
`HYGIENE_KINDS`, ruling 381). UNKNOWN never raises a finding and never resolves one (ruling 380).

`SETTING_MAIL_APPS_UNUSED` is the exception to "risky": raised for an OU where IMAP or POP is on by an explicit policy,
the scan read the mail-app keys (`SignalSet` has them), and no seat in the OU used that protocol within the usage window.
It is never raised where anyone used it (ruling 383).

Each finding gets one `REVIEW` proposal, `Realisable.NONE`, no figure, with an Admin console link (paths confirmed live
in plan Task 1; an unconfirmed path falls back to `https://admin.google.com/`, ruling 387). Verbatim text
(`ProposalText.settings*`), `{ous}` = up to three paths, "and {k} more":

- 2SV: "2-step verification is not enforced for {n} {person/people} in {ous}. {m} of them have not turned it on (Google's
  account report). Enforcing it makes every account there use a second step to sign in."
- Forwarding: "People in {ous} can forward their mail automatically to any address outside your domain. Limiting
  forwarding to your own domain keeps a leaver's or a hijacked account's mail from flowing out unseen."
- Mail apps: "{Protocol} is on in {ous}, but nobody there used a mail app with it in the last {days} days. Turning it off
  removes a way to reach those mailboxes that nobody uses."
- Drive: "Files in {ous} can be shared with anyone who has the link, including people outside your domain. If that is
  not intended, limit sharing in the Admin console."
- Marketplace: "People in {ous} can install any Google Workspace Marketplace app. Allowing only the apps you list keeps
  unknown apps from reaching your domain's data."

A " (for some people there, through a group or licence rule)" clause follows an OU risky only via an exception.

### 1.6 Storage: V44, expand-only

```
security_read_scan                     -- one row per scan, as admin_log_scan
  scan_job_id      uuid pk; tenant_id uuid not null → tenant on delete cascade
  org_units        text not null check in ('READ','NOT_GRANTED','NOT_ENABLED','PERMISSION_DENIED','FAILED')
  settings         text not null check in ('READ','PARTIAL','NOT_GRANTED','NOT_ENABLED','PERMISSION_DENIED','FAILED')
  roles            text not null check in ('READ','NOT_GRANTED','NOT_ENABLED','PERMISSION_DENIED','FAILED')
  read_types, unread_types, not_readable_types   text[] not null default '{}'
  read_at          timestamptz not null
  fk (tenant_id, scan_job_id) → scan_job (tenant_id, id) on delete cascade

org_unit_seen                          -- the OU tree as this scan read it
  tenant_id, scan_job_id, org_unit_id text, path text (≤ 500), parent_id text null
  pk (scan_job_id, org_unit_id); fk as above

setting_verdict
  tenant_id, scan_job_id, check_id text check in the six, org_unit_id text,
  verdict text check in ('RISKY','OK','UNKNOWN'), source text check in ('POLICY','DEFAULT','EVIDENCE','NONE'),
  facts jsonb not null default '{}' check (octet_length(facts::text) <= 2000),
  exceptions int not null default 0, risky_exceptions int not null default 0, unknown_reason text
  pk (scan_job_id, check_id, org_unit_id); fk as above

role_assignment_seen
  tenant_id, scan_job_id, assignment_id text, role_name text (≤ 100), super_admin_role boolean, system_role boolean,
  assignee_kind text check in ('SEAT','GROUP','UNMATCHED'), seat_id uuid null, scope_org_unit_id text null (null: whole domain),
  conditional boolean not null, expires_at timestamptz null
  pk (scan_job_id, assignment_id); fk (tenant_id, seat_id) → seat on delete set null (seat_id)
```

`facts` holds the whitelisted reduced fields only (booleans and enum values, `enforcedFrom` as a date, counts of
allowlisted apps and OAuth mail clients, never their ids, ruling 378). Retention follows the scan (12 months, the two
newest kept), as every per-scan table; `ScanFailureWriter` deletes a failed scan's rows; disconnect cascades. The raw
responses are `scan_evidence` rows (30 days), restricted by the `fields` masks above.

### 1.7 States the admin sees

| State | When | Security says |
|---|---|---|
| Hidden | `SECURITY_READS` off for this tenant (§5) | nothing |
| Offer | on, scope not held | "Check your Admin console settings" (§4.1) |
| Waiting | granted, no scan read it yet | "Radar reads your settings on the scan now running." |
| Read | `settings` READ or PARTIAL | the table (§4.1); an unread check says "Could not read this setting on this scan." |
| Refused | 403 | "Google refused to show Radar your settings. Only a super administrator can read them: {email} may no longer be one. Nothing is shown as fine." |
| Failed | anything else | "Radar could not read your settings on this scan. That does not mean they are fine." |
| No OU access | org units not READ | "Radar needs to see your organisational units to tell which setting applies where. {Grant again}" |

## 2. Admin roles (`admin.directory.rolemanagement.readonly`)

- **Read:** `roles.list` (`fields=nextPageToken,items(roleId,roleName,isSystemRole,isSuperAdminRole)`, never privileges
  or descriptions) and `roleAssignments.list` without `userKey` (`fields=nextPageToken,items(roleAssignmentId,roleId,assignedTo,assigneeType,scopeType,orgUnitId,condition,expirationDetails)`),
  `maxResults=100`, paged, at most 20 pages; same failure pattern; one evidence row per page.
- **Matching:** `assigneeType` USER whose `assignedTo` equals a seat's `google_user_id` → SEAT; GROUP → GROUP (members
  unknown: Radar holds no group scope); a USER id with no seat (a service account, a deleted user) → UNMATCHED, "an
  account Radar has no record of" (ruling 394). `scopeType` ORG_UNIT → the OU's path from `org_unit_seen`, else "an
  organisational unit". `condition` set → `conditional`. Role name: a fixed display table for Google's system role names
  (`_SEED_ADMIN_ROLE` → "Super Admin", the other `_…_ROLE` names as listed in the plan), otherwise the name as Google
  gives it, cut to 100 characters (ruling 392).
- **Roles add, never remove (ruling 391):** an assignment makes a seat an admin and names its roles; a missing one never
  makes a seat the Directory flags as admin a non-admin (it may hold the role through a group). The write check
  (`ActionRules.freshUser`) stays on the Directory flags.
- **Where it shows:** Security's account-hygiene table gains each admin's role names ("Super Admin", "Help Desk Admin
  for /Sales", "until 4 December"); a new "Admin roles" list under it shows every assignment, groups and unmatched
  accounts included. Ask Radar's `WHO_ADMINS` items use the role names when the roles were read, and add "{n} {group
  holds/groups hold} an admin role: everyone in {it/them} is an admin, and Radar cannot see who that is." (ruling 510).
- **One finding, `ADMIN_ROLE_VIA_GROUP`** (`DOMAIN`, details: role names and count), raised when the roles read shows a
  GROUP assignment, resolved when a READ shows none, untouched when not READ. REVIEW, `CONSOLE_ROLES`: "{n} {group
  holds/groups hold} admin roles ({role names}). Anyone added to {that group/those groups} becomes an admin without an
  admin role appearing on their account. Open the role in the Admin console to see which group." (ruling 393). The
  existing `ADMIN_ROLE` review gains the role names.

## 3. The archive action (`admin.directory.user`)

### 3.1 What runs

- **Kinds:** `ARCHIVE_USER`, its undo `UNARCHIVE_USER` (`ActionRules.inverseKind`), both `needsDirectoryWrite`.
- **Writer:** `GoogleWorkspaceWriter.setArchived(userId, archived)`: `PUT /admin/directory/v1/users/{id}` with body
  `{"archived": …}` and `fields=id,primaryEmail,suspended,archived`, the same path segment and verb as `setSuspended`.
  `USER_READ_FIELDS` gains `archived`. `ArchitectureTest` grows by exactly one: the writer interface's methods are
  pinned to six (two reads, four writes) and the PUT bodies to `{suspended}` or `{archived}` (ruling 396).
- **Fresh read, then the write (ruling 397):** `getUser` by Google id. `ARCHIVE_USER` goes ahead only when Google says
  `suspended: true`, `archived: false`, both admin flags false; else SKIPPED_CHANGED `NOT_SUSPENDED`,
  `ALREADY_ARCHIVED`, `USER_IS_ADMIN`, `USER_GONE`; missing flags FAILED. `UNARCHIVE_USER` needs `archived: true`
  (`NOT_ARCHIVED` otherwise) and is not refused for an admin role, as every undo.
- **Outcome:** `ActionRules.outcomeOf` unchanged. A 2xx to `UNARCHIVE_USER` whose body still says `archived: true` is
  FAILED `UNARCHIVE_NO_FREE_LICENCE`: Google's documented behaviour when no licence is free, and nothing changed
  (ruling 501). A 4xx to `ARCHIVE_USER` is FAILED with Google's message shown, which is how a domain without an
  Archived User subscription finds out; nothing is checked for it beforehand (ruling 502).
- **Evidence:** the read and the write verbatim in `action_evidence`, as every write (Rule 8, Rule 9).

### 3.2 When it is proposed

- **By the rules (ruling 398):** with archive on for the tenant and actions on, the existing Archived User REVIEW
  (2026-11-19 spec §4, `about = SUSPENDED_STILL_LICENSED`) becomes an `ARCHIVE_USER` proposal under the same conditions
  (a HIGH-confidence suspended seat that passes `writeBlocker`, holds a Workspace SKU with an Archived User SKU, holds no
  Archived User licence). Off, the REVIEW stays exactly as now.
- **By the admin:** People's Propose menu offers "Archive account" on a suspended seat that is not an admin and holds a
  mapped Workspace SKU (`CreatedVia.ADMIN`), under the same `writeBlocker`.
- **No figure (ruling 399):** the text carries the comparison (`ProposalText.archiveInstead` sentences 1, 2, 4 and 5
  unchanged; sentence 3 becomes "If your domain has no Archived User subscription, Google refuses and nothing changes;
  the Admin console offers one when you archive by hand." or the existing "already has {n}" variant; and sentence 4 adds
  "Its data keeps counting toward your domain's storage."). No total moves.
- **Exclusive with the release (ruling 500):** approving an `ARCHIVE_USER` is refused (409 `OTHER_CHANGE_APPROVED`)
  while a release on the same seat is APPROVED or running, and the reverse; the executor skips a release on a seat with
  a DONE archive newer than the newest scan (`SEAT_ARCHIVED`).
- **Approve dialog:** "Radar will archive {email} in Google Workspace. The account cannot sign in afterwards, and
  Google frees its {SKU} licence within 24 hours." **Undo dialog:** "Google brings the account back only if a {SKU}
  licence is free. If none is, Google keeps it archived and Radar says so." Undo is offered while no later action
  touched the seat and no scan has shown it unarchived by someone else (`undoClosedAt`), with no time limit.

### 3.3 Re-enabling suspensions

Built and tested; off by ruling 91. Nothing in the code changes. Once Google verifies `admin.directory.user`:
`AGENT_SUSPENSIONS_ENABLED=true`, the preview list emptied, the suspension copy restored in the privacy policy §3 and
DPA annexes (`docs/legal/README.md`, 2026-11-03 entry), and `docs/OAUTH-VERIFICATION.md`'s status updated (ruling 504).

## 4. Interface

### 4.1 Security: "Admin console settings" (`id="settings-audit"`)

- **Offer:** heading "Check your Admin console settings"; "Radar can check six settings that decide how exposed your
  domain is: 2-step verification, automatic forwarding, mail apps (IMAP and POP), third-party app access, Drive sharing
  and Marketplace apps. Google will ask you to let Radar see your settings, organisational units and admin roles. Radar
  only reads them and changes nothing." Button "Allow Radar to read settings" →
  `/oauth2/grant?feature=SECURITY_READ&return=%2Fsecurity%23settings-audit`.
- **Read:** one row per check: its name, a state per OU ("Risky", "Fine", "Could not tell") with active-user counts,
  OUs with no active seat folded into "and {k} empty units", the source in small type ("Google's default", "set in the
  Admin console", "seen in Google's sign-in log"), why an UNKNOWN is unknown, and "Open in Admin console". A check with a
  finding links its REVIEW. "From the scan of {date}."
- A partial grant shows the read parts and, for each missing scope, "Radar was not allowed to see {settings / org units /
  admin roles}." with "Allow" again.

### 4.2 Elsewhere

- **Security, account hygiene:** role names per admin; "Admin roles" list (§2).
- **Settings, Approved actions → "Permissions"**: "Read settings, org units and admin roles: allowed / partly / not yet"
  and "Change accounts (suspend, archive): allowed / not yet", each with its grant link when the feature is on.
- **People and Home:** archive proposal cards, the Propose item, Activity → Actions rows "Archived" / "Unarchived".
- **Session DTO:** `securityReadsEnabled`, `archiveEnabled` beside `suspensionsEnabled`.
- No new briefing section: the REVIEWs reach the briefing as proposals already do. No new Ask chip (decided against).

## 5. Flags, grants and preview

| Flag | Default | Gates |
|---|---|---|
| `SECURITY_READS_ENABLED` (`licencereclaim.security-reads.enabled`) | false | the offer, the `SECURITY_READ` grant, the stage's Google calls, the six findings and `ADMIN_ROLE_VIA_GROUP` |
| `SECURITY_READS_PREVIEW_CUSTOMER_IDS` | empty | the same, for the listed Google customer ids only |
| `AGENT_ARCHIVE_ENABLED` (`agent.archive-enabled`) | false | archive proposals, approval, execution; requires `agent.actions-enabled` |
| `AGENT_WRITE_PREVIEW_CUSTOMER_IDS` (`agent.write-preview-customer-ids`) | empty | suspensions and archive for the listed customer ids only |
| `AGENT_SUSPENSIONS_ENABLED` | false | unchanged |

One `FeatureGates` component answers `securityReads(tenant)`, `suspensions(tenant)`, `archive(tenant)`; every reader of
`props.suspensionsEnabled` moves to it (ruling 389, 505). Off for a tenant, nothing proposes, approves, runs, requests a
scope or calls Google for that feature, even if the scope is already held.

**Grants (ruling 370, 509):** `/oauth2/grant?feature=DIRECTORY_WRITE|SECURITY_READ`; no `feature` means
`DIRECTORY_WRITE`, so old links keep working; an unknown feature or one off for the tenant is 404. The URL asks for
`SENSITIVE` plus the feature's scopes with `include_granted_scopes=true` and `login_hint`, so Google shows only what is
new. `GrantMark` carries the feature. `extendGrant` stores whatever was granted and answers `EXTENDED` when every scope of
the feature is held, `PARTIAL` otherwise (ruling 508). A `SECURITY_READ` grant that adds any scope starts a scan at once,
counted as the tenant's manual start (ruling 390); a `DIRECTORY_WRITE` grant wakes the runner as today.

## 6. What only live Google settles, and the film

### 6.1 Checked live before building on it (plan Task 1, the owner's tenant, read-only)

1. **`policies.list` under the super admin's own OAuth** (APIs Explorer is three-legged). If refused, the settings audit
   is not built (ruling 369); roles and archive go on.
2. Whether `setting.type` carries `settings/`, and that the anchored per-type filter is accepted.
3. Field casing in `setting.value`.
4. Which `SYSTEM` policies come back on a domain with nothing set (do defaults appear as `SYSTEM` policies?).
5. `policyQuery.orgUnit`'s id format against `orgunits.list`'s `orgUnitId`.
6. That a root policy applies to a child OU, and a child override has the greater `sortOrder`.
7. Whether `allowed_forwarding_destination` is present when forwarding was never limited.
8. What "Allow users to access any third-party apps" looks like in `unconfigured_third_party_apps` (if it maps to a
   value, a later ruling makes it RISKY; until then it is shown, not judged).
9. The six Admin console paths.
10. `roleAssignments` page size, whether a group-held role sets `isDelegatedAdmin`, and the system role names returned.
11. Whether each new scope is labelled sensitive in the Cloud Console (if any is restricted: stop, CLAUDE.md §3).

**Results, 2026-11-20 (APIs Explorer, the owner's super admin, `cloud-identity.policies.readonly` only, empty filter,
default page size; nothing saved):**
- Item 1: **works.** `policies.list` answers 200 to the super admin's own three-legged OAuth; no service account needed.
- Item 2: `setting.type` **carries the `settings/` prefix** (e.g. `settings/gmail.user_email_uploads`).
- Item 3: `setting.value` fields are **camelCase** (`serviceState`, `enableMailAndContactsImport`).
- Item 4: on this domain 34 policies came back on the first page (and a `nextPageToken`): 33 `ADMIN` service-status
  policies and one `SYSTEM` policy (`settings/gmail.user_email_uploads`). Defaults for the audited types did **not** appear
  as `SYSTEM` policies, so "no policy" stays "no policy" (Google default or "could not tell", per §1.3).
- Item 5: `policyQuery.orgUnit` is `orgUnits/{id}`, and `policyQuery.query` names the same id as `orgUnitId('{id}')`.
- Item 6: `policyQuery.sortOrder` is a number (seen: `101`, `201.00045`…`201.00048`); the parent/child order itself was not
  exercised (one OU on this domain).
- **New fact, not in the design:** a policy's `query` can also carry a **licence condition**, e.g.
  `… && entity.licenses.exists(license, license in ['/product/Google-Apps/sku/1010020027'])`. Such a policy applies only to
  users holding that SKU inside the OU. Ruling 514: the reducer treats any policy whose query has a condition other than the
  OU (licence, group) as applying to **part** of the unit: it can make the unit RISKY (some users) but never FINE, exactly
  as a group rule (§1.3).
- Items 7–10 are left to the e2e stub's defensive parsing and the first live preview run; item 11 is read off the Cloud
  Console dialog when the owner adds the scopes (§7.2), and any "restricted" label stops the submission (CLAUDE.md §3).

**Checked at filming, on the owner's domain with the preview flags (§7.3):** the archive `PUT` body and response; the
`suspended` flag after archive and unarchive; Google's answer to archive without an Archived User subscription and to
unarchive with no free licence.

### 6.2 The e2e stub (plan Task 7)

New host `cloudidentity.googleapis.com`; routes for `v1/policies` (refuses a filter outside the ten anchored ones, a
`pageSize` over 100, a `pageToken` with changed parameters; pages one type in two; answers 429 once at the second
request to prove pacing and retry), `orgunits` (root, `/Sales`, `/Sales/EU`, `/Leavers`), `roles`, `roleassignments`
(admin@ super admin; carol@ Help Desk for `/Sales`, until a date; a group holding User Management; an unmatched user id),
and `PUT users/{id}` accepting `{"archived": …}` only. Fixture policies: forwarding to any address at the root, limited
to internal in `/Sales` with bob@ (who forwards outside: the evidence upgrade), 2SV enforced only in `/Sales`, IMAP on by
policy in `/Leavers` (nobody uses it) and at the root (dave@ uses it), Drive defaults, Marketplace allowlist with two
apps. A consent stand-in (`/__e2e/consent`, the authorization endpoint made a property) returns to the real callback with
the requested scopes, minus any named in `?untick=`. Scenarios: `policies-refused` (403), `policies-disabled` (403
`SERVICE_DISABLED`), `policies-type-400`, `orgunits-refused`, `roles-refused`, `unarchive-no-licence`.

## 7. The Google submission package

### 7.1 Scopes in this request

Added: `https://www.googleapis.com/auth/admin.directory.user` (back), `https://www.googleapis.com/auth/cloud-identity.policies.readonly`,
`https://www.googleapis.com/auth/admin.directory.orgunit.readonly`, `https://www.googleapis.com/auth/admin.directory.rolemanagement.readonly`.
Kept: `admin.directory.user.readonly`, `admin.reports.usage.readonly`, `admin.reports.audit.readonly`, `apps.licensing`,
`openid`, `email`, `profile`. The three held texts are folded into the same save: the usage scope's storage sentence and
the audit scope's admin-log text (both in `docs/OAUTH-VERIFICATION.md`). The plan's docs task writes the per-scope texts,
the one combined box, the reply, the console steps and the shot list into `docs/OAUTH-VERIFICATION.md`; drafts:

**`cloud-identity.policies.readonly`** (incremental)
> Used only when the administrator opens the settings check on the Security screen and allows it. WorkspaceRadar lists
> ten Admin console settings with the Cloud Identity Policy API (`policies.list`, one setting type per request): 2-step
> verification enrollment, enforcement and allowed methods; Gmail automatic forwarding, IMAP and POP access; access for
> unconfigured third-party apps; Drive external sharing; and Marketplace app access and allowlist. It shows, per
> organisational unit, which of them leave the domain exposed, with a link to the Admin console setting. It reads
> nothing else and changes no setting. The read-only scope is the narrowest that permits `policies.list`.

**`admin.directory.orgunit.readonly`** (incremental, asked together with the one above)
> Lists the domain's organisational units (`orgunits.list`: id, path, parent only) so that each setting read with the
> Policy API, which names units by id, can be shown for the unit's path and for the users in it. Read-only; no unit is
> created, changed or deleted.

**`admin.directory.rolemanagement.readonly`** (incremental, asked together with the two above)
> Lists the domain's admin roles and role assignments (`roles.list`: id, name, whether system or super admin role;
> `roleAssignments.list`: who holds which role, for the whole domain or one unit, and until when), so the Security screen
> shows who can administer the domain and how, including roles held through a group. Privileges and descriptions are
> not requested. Read-only.

**`admin.directory.user`** (incremental; not requested at connect)
> Used only to set one user's `suspended` or `archived` flag (Directory API `users.update`) when the administrator
> approves that specific proposal in the app: suspending an inactive account, or archiving a departed, suspended one so
> its data is kept without a full licence; and the undo of each. It is requested at the moment of the first such
> approval, from a signed-in session and only for the account that connected the domain. Every call is preceded by a
> fresh read of the user and logged with Google's request and response; no other field is written, and no user is
> created or deleted. `admin.directory.user` is the narrowest scope that permits these two flags.

### 7.2 Console steps (the owner, Google Cloud project `workspaceradar`)

1. APIs & Services → Library → **Cloud Identity API** → Enable. (Admin SDK API is already on.)
2. Google Auth Platform → Data Access → Add or remove scopes → paste the four scopes of §7.1 → Update. Each must be
   listed under "sensitive"; if one is under "restricted", stop and tell me. **Do not save yet.**
3. Leave the Marketplace SDK's App Configuration scopes as they are: they are what an admin install grants, and the new
   scopes are asked at the moment of use (plan Task 1 confirms the consent screen still matches).
4. After the video is uploaded (unlisted): one save on Data Access with the combined justification and the video link.
5. Verification Center: submit; reply on Google's thread with the drafted reply.
6. On approval: production `.env` gets `SECURITY_READS_ENABLED=true`, `AGENT_ARCHIVE_ENABLED=true`,
   `AGENT_SUSPENSIONS_ENABLED=true`, both preview lists emptied, then the Deploy workflow (the owner's dispatch).

**As built (rulings 513, 515):** archive dropped, so only the three read scopes are added, `admin.directory.user` stays out,
and step 6 is `SECURITY_READS_ENABLED=true` with `SECURITY_READS_PREVIEW_CUSTOMER_IDS` emptied. The steps as they stand, the
first preview run and the film are in `docs/OAUTH-VERIFICATION.md`, "Third submission".

**Rolling back (deploy note).** The previous release reads `agent_finding.kind` with `FindingKind.valueOf`: after any scan
on this release that raised a settings or role finding, a rolled-back build throws in `findings.open()` (Home, Activity, the
scan hook). Before starting the older build, delete the REVIEW proposals about the six new kinds
(`split_part(proposal_key, '|', 4)` in `SETTING_2SV_NOT_ENFORCED`, `SETTING_FORWARDING_OUTSIDE`, `SETTING_MAIL_APPS_UNUSED`,
`SETTING_DRIVE_PUBLIC_LINKS`, `SETTING_MARKETPLACE_ANY_APP`, `ADMIN_ROLE_VIA_GROUP`), then the findings of those kinds, and
the sessions' pending grant marks (`spring_session_attributes.attribute_name = 'oauth_grants'`, which now hold a
`GrantFeature`). The V45 tables and the stored read scopes are harmless to leave. The exact SQL is in
`docs/OAUTH-VERIFICATION.md`, "Rolling back past this release".

### 7.3 The film (shot list; the owner records)

Prerequisites: production deployed with both preview lists set to the owner's customer id only; the grant revoked at
myaccount.google.com/permissions; a sub-OU `/Demo` with forwarding limited to internal addresses and 2SV enforcement off,
holding the non-admin test user; that user licensed, at least 30 days old, never signed in, automatic licensing off; an
Archived User subscription for one seat (open question for the owner, below).

1. Landing → Connect → client id readable in the address bar → consent with every scope readable → grant.
2. Home after the scan.
3. **Policies, org units, roles:** Security → "Check your Admin console settings" → "Allow Radar to read settings" →
   Google's additional-access screen listing the three scopes with the client id → grant → back on Security, the scan
   runs → each check with its OUs. Admin console beside it: Gmail → End user access → automatic forwarding for `/Demo`
   and for the root, matching Radar's two rows; 2SV for `/Demo`. Change one value in the console, rescan, show Radar's
   row change.
4. **Roles:** Security's admin list and "Admin roles"; the Admin console's Admin roles page beside it.
5. **Suspend (write):** People → the test user → Propose → Suspend account → Approve → the card asks for permission →
   Google's screen for `admin.directory.user` alone, client id → grant → the approval runs → Admin console: suspended →
   Activity → Actions: request and response → Undo → Admin console: active. Suspend it again by hand.
6. **Archive (write):** People → the test user (suspended) → Propose → Archive account → Approve → Admin console:
   archived, Archived User licence assigned → Activity → Actions → Undo → Admin console: back, suspended, licensed.
7. Settings → Permissions; Disconnect section, not confirmed.

### 7.4 Privacy policy, DPA and the data inventory (plan Task 8)

- `docs/DATA-INVENTORY.md` §1 gains the four scopes and calls; §2 the four tables (`security_read_scan`,
  `org_unit_seen`, `setting_verdict`, `role_assignment_seen`) and the new evidence rows; §3 their retention (per scan,
  12 months; evidence 30 days; actions 365 days); §5 that OU paths and custom role names are text an administrator typed.
- Privacy policy §3 (what we read): rows for the three read scopes ("which of ten Admin console settings apply to each
  organisational unit; the units' names and paths; admin roles and who holds them, for which unit and until when"), and
  `admin.directory.user` back with "suspend or archive a user, and undo it, only when you approve that change". §4
  (what we store) and §5 (retention) the new rows. Dated the day it ships.
- DPA Annex 1: the same categories and retention; Annex 2 (processing operations): suspending and archiving on approval.
  `docs/legal/README.md` logs the change. Factual, under the owner's delegation; no lawyer review (owner's decision).
- `docs/FEATURES.md`, `CLAUDE.md` §1 (four Google writes, `ArchitectureTest` allow-lists four), `docs/STATUS.md`.

## Decided against

- **Domain-wide delegation** for the Policy API: it needs the customer to configure a service account; zero-friction
  (Rule 4) rules it out.
- **Guessing OU placement without the org-unit scope**, and evaluating CEL licence clauses: unknown instead.
- **Naming groups** (needs `admin.directory.group.readonly`), the Alert Center (`apps.alerts` is "see and delete"),
  Groups Settings (read/write only), `admin.datatransfer`, the Allowlisted Domains API: each later, in its own spec.
- **Fixing a setting from Radar:** none of the ten is "Mutate supported", and Rule 8's write list stays four.
- **A figure on an archive proposal** while the Archived User price is the admin's alone; a subscription pre-check that
  could only guess.
- **An Ask chip for the settings audit** and a briefing section: the REVIEWs already reach both surfaces as proposals.
- **One combined Policy filter:** a single 400 would blind all six checks.
- **Judging the third-party-apps setting** before live data shows how "allow any app" is returned.

## What is uncertain

The items of §6.1 and the filming checks; whether Google's review accepts the three read scopes on one consent trip;
whether admins installing from the Marketplace see the new scopes there (they should not, since the SDK list is
unchanged); and whether every Business edition returns the Policy API (Google says "all Google Workspace customers").
