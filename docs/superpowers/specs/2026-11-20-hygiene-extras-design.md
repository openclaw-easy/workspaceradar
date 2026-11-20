# Admin sign-in strength, super admin recovery, mail DNS, Google's account warnings, the action log CSV, storage pressure and the app list (2026-11-20)

Should-have items 9, 10, 11, 12, 13, 15 and 17 of the prioritized build list in `reports/Competitor feature gap analysis.md`.
Design decisions are the owner's delegation to me; the bar is robustness and correctness, and where dormancy, prices or
evidence are touched the conservative option wins. Branch `hygiene-extras-2026-11`. Nothing deploys without the owner.

**No new OAuth scope, no change to the consent screen, never a restricted scope.** Every Google read below sits under a
scope the app already holds and Google verified on 2026-11-05: `admin.directory.user.readonly` (#11),
`admin.reports.usage.readonly` (#9, #10, #17), `admin.reports.audit.readonly` (#10, #13). #12 reads public DNS only;
#15 reads our own database. The owner approved reads under held scopes beyond the saved justification text (2026-11-19);
the held wording is updated in `docs/OAUTH-VERIFICATION.md` (§9) and saved with the next scope request, never now. No new
Google write: `ArchitectureTest`'s three writes are unchanged. An optional read never fails a scan, unknown is never
"none", nothing here is a use signal (Rule 2), and no savings figure moves.

Not in this batch: #14 (scheduled actions, M) and #16 (Drive sharing, M–L, a high-volume log). Rulings continue at
**400** (`docs/decisions/2026-11-20-hygiene-extras-rulings.md`), clear of the parallel item-8 branch (369 onwards).

**Migration:** everything is one expand-only file, **V44** (`V44__hygiene_extras.sql`). The item-8 branch may also add a
migration; whichever branch merges second renumbers its file to the next free version before merging.

## Google's documentation this rests on (fetched 2026-11-20)

| What | Where |
|---|---|
| `accounts:is_2sv_protected` (boolean, "protected by 2-step verification"), `num_passkeys_enrolled`, `num_security_keys` (integers); no parameter for SMS, phone, authenticator or backup codes | [User Accounts usage parameters](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/users-accounts) |
| `accounts:num_users_used_quota_lt_50percent`, `_ge_50_lt_80percent`, `_ge_80percent` (integers; the last "used more than 80% of their storage quota"); `accounts:authorized_apps` (`message`: "List of third party applications with access to users' data under any scope. Includes the number of users per application.", no sub-fields documented) | [Customer Accounts usage parameters](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/customers-accounts) |
| `login` events: `account_warning` type `account_disabled_password_leak`, `account_disabled_hijacked`, `account_disabled_generic`, `account_disabled_spamming`, `account_disabled_spamming_through_relay`, `suspicious_login`, `suspicious_login_less_secure_app`, `suspicious_programmatic_login`, `user_signed_out_due_to_suspicious_session_cookie` (each with `affected_email_address`, "Email-id of the user affected by the event"); `attack_warning` type `gov_attack_warning` (no parameters; message "{actor} might have been targeted by government-backed attack"); `login_success` with `login_challenge_method` (55 documented values incl. `passkey`, `security_key`, `google_authenticator`, `google_prompt`, `idv_preregistered_phone`, `backup_code`, `password`) and `login_type` | [Login audit events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/login) |
| Login log lag "Near real time (couple of minutes)", kept 6 months; customer and user reports lag 1–5 days | [Data retention and lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times) |
| `recoveryEmail` ("Recovery email of the user"), `recoveryPhone` (E.164) on the user resource | [Directory users](https://developers.google.com/workspace/admin/directory/reference/rest/v1/users) |
| DKIM: "The default prefix selector is google"; host `google._domainkey`; the prefix can be changed | [Set up DKIM](https://knowledge.workspace.google.com/admin/security/set-up-dkim) |
| SPF: "v=spf1 include:_spf.google.com ~all"; "Google recommends you use ~all" | [Set up SPF](https://knowledge.workspace.google.com/admin/security/set-up-spf) |
| DMARC: TXT at `_dmarc.example.com`; start at `p=none`; SPF and/or DKIM first | [Set up DMARC](https://knowledge.workspace.google.com/admin/security/set-up-dmarc) |
| MX: "The Google Workspace MX record value is smtp.google.com"; "the legacy MX record values are still supported" (they start with "aspmx") | [MX records](https://knowledge.workspace.google.com/admin/domains/set-up-mx-records-for-google-workspace) |
| `token` log: `authorize`, `revoke`, `request`, `deny`, `activity` with `app_name`, `client_id`, `scope`; "a couple of hours" lag | [Token events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/token) |

## 1. Admin sign-in strength (#10)

### 1.1 Reads

- **The Accounts usage report** `HygieneStage` already reads gains `accounts:is_2sv_protected`,
  `accounts:num_passkeys_enrolled`, `accounts:num_security_keys` (`HygieneEngine.STRENGTH_PARAMETERS`). They are
  *optional*: before the report, `OptionalSignalGuard.probeNames(client, reportDate, names)` asks a one-row page, as
  the mail-app keys do (spec 2026-11-19 §1, plan correction 2). A refusal drops all three for the scan; the report is
  then read exactly as today and `hygiene_scan.strength_read = false`. A rejected name can never fail the hygiene report.
- **Which second factor an admin actually used**, from the `login` log: for each active seat whose Directory flags say
  admin (`GoogleUser.isAdmin == true`), at most **25**, lowest seat id first, one listing
  `activity/users/{email}/applications/login?eventName=login_success&startTime={now − 30 days}&maxResults=1000`,
  `fields=nextPageToken,items(id/time,events(name,parameters(name,value,multiValue)))`, at most 3 pages. No `ipAddress`,
  no `actor`. Client method `getSignInMethods(userEmails, start): SignInMethodListing`, optional, never throws.
  - Kept per admin: the distinct `login_challenge_method` values of `login_success` events (each matched against
    `[a-z_]{1,40}`, anything else dropped), and the latest time a sign-in carried `idv_preregistered_phone` or
    `idv_any_phone` (`phoneCodeAt`). Nothing else: no times of other sign-ins, no `login_type`, no `is_suspicious`.
  - State per admin: `READ` (all pages), `PARTIAL` (more than 3 pages: a method seen still counts, nothing is claimed
    absent), `UNREAD` (refused, failed, unparseable; a 404/400 on that one user is that user's, the 403 or a spent retry
    budget stops the rest, the ruling 193 pattern), no row (not asked: over the cap, or not an admin).
  - Evidence: `reports` / `activities.list login login_success`, every parameter but `login_challenge_method` removed
    before recording (`SignInMethodEvidence.rebuild`).

### 1.2 Storage (V44)

- `seat_hygiene` gains `two_sv_protected boolean`, `passkeys_enrolled int`, `security_keys int` (nullable, `>= 0`; null is
  unknown). `hygiene_scan` gains `strength_read boolean` (null on scans before V44).
- `admin_account_scan` (one row per scan: `fetched`, `unavailable_reason`, `admins_over_cap int`) and
  `admin_account_fact` (one row per admin seat asked: `sign_in_state`, `sign_in_methods text[]`, `phone_code_at
  timestamptz`, plus §2's recovery columns). Both cascade from the tenant and the scan; tenant-scoped composite keys (V9).

### 1.3 Finding `ADMIN_NO_PASSKEY` (SEAT)

An active seat with `admin == true`, `twoSvEnrolled != false` (an admin without 2SV is already `NO_2SV`, one card is
enough), `twoSvProtected != false` (Security already says "Not protected by 2-step verification", ruling 474), and `passkeysEnrolled == 0` and `securityKeys == 0`, both known. Joins `HYGIENE_KINDS`, and is unavailable on a
scan with `strength_read != true`. A seat whose two counts are unknown keeps its open finding (`strengthUnknownSeats`,
the `signInUnknownSeats` pattern). Details: `superAdmin`, `twoSvProtected`, `phoneCodeOn` (tenant-zone date of
`phoneCodeAt`, only with state `READ` or `PARTIAL`).

A `REVIEW` proposal, once per finding (`raisedReviewKeys`), link `CONSOLE_USERS`, no figure. `ProposalText.adminNoPasskey`:

> This admin account has no passkey or security key, so its second sign-in step can be phished.{ It signed in with a code
> sent to a phone on {D}.} Ask its owner to add a passkey under their Google Account's security settings, and consider
> requiring security keys for admin accounts.

### 1.4 The Security screen

Account hygiene gains an "Admin accounts" table, one row per seat with `admin == true` (names people, as People does):
the address; "Super admin" or "Delegated admin" (or "Admin"); **Sign-in protection**: "Passkey or security key" (either
count > 0) / "2-step verification, no key" / "Not protected by 2-step verification" (`twoSvProtected == false`) /
"Unknown"; **Second steps used, last 30 days**: the methods in words ("Passkey", "Security key", "Authenticator app",
"Google prompt on a phone", "Code sent to a phone", "Backup code"; any other value as "Other (Google: {value})"),
"None seen" only for `READ` with no second step, "Could not check" otherwise; and §2's recovery column. Under it:
"From Google's account report of {date} and its sign-in log. Radar cannot see whether a phone code comes by text or by
call, and keys are counted as enrolled, not as used."

## 2. Super admins with no recovery email or phone (#11)

### 2.1 Read: presence only, the value never kept

- For each active seat with `isSuperAdmin == true`, at most **20**, lowest seat id first, one
  `GET /admin/directory/v1/users/{googleUserId}?fields=id,recoveryEmail,recoveryPhone` (`getRecoveryPresence(userIds):
  RecoveryListing`, optional, never throws). `listUsers`' field mask is **not** widened: nobody else's recovery details
  are ever requested.
- The response is reduced to presence **inside the client, before anything else sees it**: `recoveryEmail` and
  `recoveryPhone` become `true` when the key is present with a non-blank value, `false` when absent, and the recorder
  receives `{"id":"…","recoveryEmail":"[present]"|"[absent]","recoveryPhone":"[present]"|"[absent]"}`
  (`RecoveryEvidence.rebuild`), plus `"keysReturned":{"recoveryEmail":true|false,"recoveryPhone":true|false}`, whether each
  key was in Google's answer at all (ruling 487: Google leaves out an unset field, so a missing key alone cannot tell "not
  set" from "not returned under this scope"). The value is never logged, never in an exception message, never in a DTO.
- Absence counts as "not set" only in a 200 whose `id` equals the id asked; anything else is unknown for that user.
  A 403 or spent retry budget stops the rest (ruling 193 pattern); a 404 is that user's.

### 2.2 Storage, finding, UI

- `admin_account_fact` gains `recovery_state text` (`READ`, `UNREAD`; no row: not asked), `recovery_email_set boolean`,
  `recovery_phone_set boolean`.
- **Finding `SUPER_ADMIN_NO_RECOVERY` (SEAT):** an active super admin with both known `false`. One present is no finding
  (ruling 412). Unavailable when `admin_account_scan.fetched` is false; an unknown seat keeps its open finding.
  `REVIEW`, once, `CONSOLE_USERS`. `ProposalText.superAdminNoRecovery`:
  > Google shows no recovery email or recovery phone on this super admin account. If its password or second step is lost,
  > getting back in needs another super admin or Google support. Add both, and keep them current.
- Security's admin table: **Recovery** for super admins: "Email and phone set" / "Email set, no phone" / "Phone set, no
  email" / "Neither set" / "Could not check"; "—" for other admins (not read).

## 3. SPF, DKIM, DMARC and MX for the primary domain (#12)

### 3.1 How DNS is queried

- **dnsjava** (`dnsjava:dnsjava`, the newest 3.6.x at least two weeks old, pinned exactly), behind an interface
  `MailDnsResolver { fun query(name: String, type: DnsType): DnsAnswer }` in package `dns/`; only `DnsJavaResolver`
  imports `org.xbill`, enforced by `ArchitectureTest`. Chosen over JNDI because it reports NXDOMAIN, NODATA and SERVFAIL
  as distinct results, retries truncated answers over TCP, and takes a per-query timeout; over DNS-over-HTTPS because a
  DoH provider would be a new recipient of customers' domain names (ruling 414).
- The system resolver (on Lightsail, the AWS VPC resolver; AWS is already the sub-processor). Per query: 3 s timeout, 2
  attempts. Stage budget 15 s: a query not started by then is `UNKNOWN`.
- `DnsAnswer`: `Records(list)` (NOERROR with data), `None` (NXDOMAIN or NOERROR/NODATA, Google's definite "nothing"),
  `Unknown(reason)` (SERVFAIL, REFUSED, timeout, network error, any exception). Only `None` can ever mean "missing".
- TXT strings of one record are concatenated before parsing (RFC 7208 §3.3); a record over 4 096 characters is
  `Unknown`. The domain goes through `IDN.toASCII`; one that fails is `NOT_CHECKED`.
- **e2e:** the harness supplies `FixtureDnsResolver` as `@Primary`, and the e2e server refuses to start if the active
  `MailDnsResolver` is `DnsJavaResolver`: dnsjava sends UDP to the resolver's address directly, which the JVM-wide
  `LocalhostOnlyResolverProvider` would not catch.

### 3.2 The checks (`MailDnsJudge`, pure)

| Query | Status (gap in bold) |
|---|---|
| `MX {domain}` | `GOOGLE` (any host `smtp.google.com`, `aspmx.l.google.com`, `alt1`–`alt4.aspmx.l.google.com`, `aspmx2`–`aspmx5.googlemail.com`, trailing dot ignored, case-insensitive); `OTHER` (mail reaches another server first, maybe a filter; shown, not a gap); `NULL_MX` (RFC 7505 "0 ."; shown); **`NONE`**; `UNKNOWN` |
| `TXT {domain}`, records starting `v=spf1` (case-insensitive, then a space or the end) | **`MULTIPLE`** (RFC 7208 permerror); **`PASS_ALL`** (an `all` mechanism with `+` or no qualifier); `GOOGLE` (`include:_spf.google.com` or `redirect=_spf.google.com` at the top level); `NOT_DIRECT` (no Google mechanism at the top level; Radar does not follow includes, so it may still cover Google; shown); **`NONE`**; `UNKNOWN`. The 10-lookup limit is not evaluated. |
| `TXT _dmarc.{domain}`, then each parent while two labels remain, stopping at the first that answers with a record (an approximation of the organisational domain without the public suffix list) | records starting `v=DMARC1`: **`MULTIPLE`**; **`INVALID`** (no `p=` of `none`, `quarantine` or `reject`); `MONITOR` (`p=none`: shown, Google's own starting advice); `ENFORCED` (`quarantine`/`reject`); `foundAt` names the domain it came from; **`NONE`** only when every name answered `None`; `UNKNOWN` if any was `Unknown` before a record was found |
| `TXT google._domainkey.{domain}` | `FOUND` (a `p=` with a value); `EMPTY_KEY` (`p=` empty, a revoked key; shown); `NOT_AT_DEFAULT` (`None`: no key under Google's default selector; another selector may exist, so never a gap); `UNKNOWN` |

### 3.3 Storage, evidence, finding

- `mail_dns_scan` (one row per scan): `domain`, `fetched`, `unavailable_reason`, `checked_at`, `mx_status`,
  `spf_status`, `dmarc_status`, `dmarc_policy`, `dmarc_found_at`, `dkim_status` (each with a check list), `details jsonb`
  (the SPF and DMARC records verbatim, each cut to 512 characters; up to 10 MX hosts; never the DKIM key, only its
  status), `octet_length(details) <= 4000`.
- **Evidence (Rule 9):** one `scan_evidence` row per query: `api = 'dns'`, `endpoint = '{TYPE} {name}'`, request
  `{"name","type"}`, body `{"result":"RECORDS|NONE|UNKNOWN","rcode":"…","records":[…]}` (TXT and MX data verbatim; a
  DKIM key replaced by `"[key, N characters]"`), `http_status = 0`. The evidence drawer labels `dns` rows "Public DNS"
  and shows no HTTP status for them.
- **Finding `MAIL_DNS_GAP` (DOMAIN), one for the whole check:** produced when at least one bold status is found. Details:
  the four statuses, `dmarcPolicy`, `dmarcFoundAt`, `gaps` (ordered list). Resolves only on a scan whose MX, SPF and DMARC
  are all answered (none `UNKNOWN`) with no gap; otherwise (stage failed, or no gap but something unknown) the kind is
  unavailable and an open finding stays. Not a figure. `REVIEW`, once per finding; link: Google's help page for the
  first gap (DMARC, SPF or MX page above). `ProposalCard` labels a `knowledge.workspace.google.com` link "Read Google's
  guide" instead of "Open in the Admin console".
- `ProposalText.mailDnsGap(gaps)`: one sentence per gap, in this order, then the closing sentence:
  - MX `NONE`: "{domain} has no MX record, so mail for it is not routed to Google." (amended by ruling 484: RFC 5321 falls back to the A/AAAA record, so "nowhere to go" overstated it)
  - SPF `NONE`: "{domain} publishes no SPF record, so receivers cannot tell which servers may send its mail."
  - SPF `MULTIPLE`: "{domain} publishes {n} SPF records; receivers must treat that as an error, so none of them counts."
  - SPF `PASS_ALL`: "{domain}'s SPF record ends in "+all" or a bare "all", which lets any server send as it." (ruling 465)
  - DMARC `NONE`: "{domain} publishes no DMARC policy."
  - DMARC `MULTIPLE`: "{domain} publishes more than one DMARC record; receivers ignore them all."
  - DMARC `INVALID`: "{domain}'s DMARC record has no valid policy (p=)."
  - Closing: "These are public DNS records, set where your domain's DNS is hosted, not in the Admin console."
- **Security screen**, a "Mail authentication" card (all four, gaps or not): one line each, e.g. "MX: Google
  (smtp.google.com)", "SPF: names Google", "DMARC: monitoring only (p=none), from {foundAt}", "DKIM: no key under
  Google's default selector "google". If you chose another prefix when you set up DKIM, Radar cannot see it." Unknown:
  "Could not look up {record} on this scan." Footer: "Checked in public DNS on {date}. Radar reads these records; it
  does not check that mail actually passes them."

## 4. Google's account warnings, "in case you missed it" (#13)

### 4.1 Reuse of the admin-log plumbing

`AdminLogEventSpec` gains `application: LogApplication` (`ADMIN`, `LOGIN`; default `ADMIN`) and `targetParameter`
(default `USER_EMAIL`). `AdminLogEvents.ALL` adds ten `LOGIN` specs in a new group **`GOOGLE_FLAGGED`** (window 180 days,
what Google keeps; these events are rare): `account_disabled_password_leak`, `account_disabled_hijacked`,
`account_disabled_generic`, `account_disabled_spamming`, `account_disabled_spamming_through_relay`, `suspicious_login`,
`suspicious_login_less_secure_app`, `suspicious_programmatic_login`, `user_signed_out_due_to_suspicious_session_cookie`
(target `affected_email_address`), `gov_attack_warning` (no parameter; target `actor.email`). Kept parameters: none
beyond who and when; the evidence keeps `affected_email_address` (the customer's own account) and drops the rest.

- Requested exactly like the admin names (one per name, `users/all/applications/login`, same mask, same paging and
  failure rules); the listing, `admin_log_scan.read_events`, dedupe, retention, rename chain and seat matching are
  shared. 52 names per scan (42 + 10). Existing consumers (timeline, leaver checklist, `ADMIN_LOG` part, Ask Radar)
  read `AdminLogEvents.ADMIN_NAMES` only, so a login event never appears as an admin change and an unread login name
  never makes the admin log "partly unread" (ruling 402).
- V44 replaces `admin_log_event_group_ck` with the same list plus `GOOGLE_FLAGGED`.
- Not dormancy: Google flagging a sign-in is not the account's use (Rule 2).

### 4.2 The briefing part `FLAGGED`

Template-only, after `ADMIN_LOG`: `NUMBER, DONE, CHANGES, ADMIN_LOG, FLAGGED, PROPOSE, WATCH`; not in `MODEL_PARTS`.
`BriefingFacts.flagged: BriefingFlagged` (counts of distinct accounts, `since`, `firstLook`, `incomplete`; default
empty). "New on S" is `AdminLogNews.newOn` over the `LOGIN` names; automated callers are **not** excluded (every one of
these is Google's own). Counts only; `BriefingPrivacyTest` covers it.

> In case you missed it, Google flagged in its sign-in log since {D}: {bits}. The Admin console's alert center and the
> account's page have the details.

First look: "…in the 7 days before this scan: {bits}." Bits, in order, each only when above zero:

| Bit | Events (distinct target accounts; an unmatched target counts once per address) |
|---|---|
| "{n} {account/accounts} disabled after a password leak" | `account_disabled_password_leak` |
| "{n} {account/accounts} disabled as hijacked" | `account_disabled_hijacked` |
| "{n} {account/accounts} disabled for spam" | the two `_spamming` names |
| "{n} {account/accounts} disabled for another reason" | `account_disabled_generic` |
| "a possible government-backed attack on {n} {account/accounts}" | `gov_attack_warning` |
| "suspicious sign-ins on {n} {account/accounts}" | the three `suspicious_*` names |
| "{n} {account/accounts} signed out over a suspicious session" | `user_signed_out_due_to_suspicious_session_cookie` |

Then, when a `LOGIN` name was unread: " Part of the sign-in log could not be read on this scan." Headline when it is
the only part: "Google's account warnings on {domain}". A week with it is never quiet. The `CHANGES` routine's subject
takes ": Google's account warnings" as it takes ": admin changes". Home's lead order appends `FLAGGED` after `ADMIN_LOG`.

### 4.3 The Security screen and the leaver checklist

- A "Flagged by Google" section above "Admin changes", from `GET /api/v1/scans/{jobId}/google-flagged` (the scan's view
  of the `GOOGLE_FLAGGED` names, 30 days, "Show 6 months"; same entitlement as Security). Rows: "{date}: Google
  {disabled {target} after a password leak | disabled {target} as hijacked | disabled {target} for spam | disabled
  {target} | warned that {target} might have been targeted by a government-backed attack | flagged a suspicious sign-in
  to {target} | signed {target} out over a suspicious session}", Google's event name in small type. States as §2.3 of
  the admin-log spec, with "sign-in log". Intro: "Google's own warnings from its sign-in log. Google also emails super
  admins about most of these; this is the list in one place, not an incident response tool."
- Leaver checklist, Suspended step, Not-seen branch: when the seat has an `account_disabled_*` event in the view,
  "Google disabled this account on {D} ({reason words})." replaces "…or Google may have suspended it."
- Not a finding and no proposal: an event is a past fact (admin-log spec, "Decided against").

## 5. Export the action log as CSV (#15)

- `GET /api/v1/agent/actions.csv`: 401 without a session; 404 when `AGENT_ACTIONS_ENABLED` is off (as `/actions`);
  **not** a paid feature (ruling 426): it is the domain's own record of changes, as undo is never gated. Every query is
  `where tenant_id = ?` from the session; there is no id parameter to cross tenants with.
- Rows: every `action_evidence` row of the tenant, newest first, at most 10 000 (`ActionRepository.export(tenantId,
  limit)`); past that a final `# truncated: the newest 10000 of {n} actions` line. Retention is unchanged (365 days).
- Columns, exactly what Activity's list and Details show, minus Google's raw bodies (ruling 427): `started_at`,
  `finished_at` (ISO-8601 UTC), `action` (the list's `actionTitle` words, server-side in `ActionText.title`), `account`
  (the seat's current address, as the list), `licence` (SKU name), `monthly_amount`, `currency`, `outcome`, `reason`,
  `approved_by`, `approved_at`, `google_precheck_status`, `google_write_status` (HTTP status codes), `undo_of_action_id`,
  `undone_by_action_id`, `action_id`, `proposal_id`. Amounts are decimal (`12.60`), never minor units.
- First line `# WorkspaceRadar action log for {domain}, exported {ISO time}. Google's full request and response for
  each action are under Activity > Actions > Details.` Every field through `csvEscape` (formula prefixes `= + - @`, tab,
  CR, then RFC 4180 quoting). UTF-8 with BOM (so Excel reads accents), CRLF line ends, `Content-Disposition: attachment;
  filename="workspaceradar-actions-{yyyy-MM-dd}.csv"`, `Cache-Control: no-store`.
- Activity's Actions tab gains "Download CSV" (a plain link), shown when the list has rows.

## 6. Storage pressure (#17)

- **Read:** the customer Accounts report, a request of its own (`getCustomerStorageBands(date): StorageBands`,
  optional), for the three band parameters, up to 2 days back as `EditionStage` does. Google's own counts: no per-user
  storage is read, so nobody's figure is held (the leaver check's rule, 11-05 §5). A missing band is unknown; all three
  missing is unread.
- **Storage:** `customer_report_scan` (one row per scan, shared with §7): `report_date`, `bands_state`
  (`READ`/`UNREAD`/`NOT_READABLE`), `users_quota_lt50`, `users_quota_50_80`, `users_quota_ge80` (nullable ints).
- **Pool:** from the edition check's `usedMb` and `StorageCheck`'s pool (`poolMbPerUser × seats`) when the domain has
  exactly one Business edition; otherwise no pool claim. Never `total_quota_in_mb`.
- **UI:** `StoragePressureLine` on Home, where the edition-fit card sits (above it when the card shows), shown when the
  bands were read and `ge80 > 0`, or the pool is at least 80 % used:
  > Storage: the domain uses about {U} GB of its {P} GB pool ({X} %). {n} of {m} users have used 80 % or more of their
  > storage quota (Google's count of {date}).
  Either sentence alone when only it is known; `m` is the sum of the three bands, and "of {m}" is left out when a band is
  missing. Inside the edition-fit card, when it recommends a move and `ge80 > 0`, a caveat line: "{n} users are already
  near their storage quota: check them before moving to a smaller pool." Not a finding, no proposal, not in email.

## 7. Third-party app list (#9), as designed in 11-05 §6

- **Read:** the customer report's `accounts:authorized_apps`, a request of its own (`getAuthorizedApps(date):
  AuthorizedApps`, optional), up to 2 days back, under `admin.reports.usage.readonly`. Effort S and no new scope, so it is
  in this batch; the `token` log (#21) is not needed for it.
- **Parse defensively** (no live payload has ever been seen): the parameter's `msgValue` is a list of objects; an entry
  counts when it has a non-negative integer `num_users` (number or numeric string); its name is `client_name` (else
  `app_name`), cut to 200 characters, or null ("An app Google gives no name for"). The parameter absent, or present with
  no countable entry while it has entries, is `UNREADABLE` (unknown, never "no apps"); present with an empty list is
  `NONE_LISTED`. `client_id` is never stored.
- **Storage:** `customer_report_scan` gains `apps_state`, `apps_unavailable_reason`, `apps_truncated`; `authorized_app`
  (`tenant_id`, `scan_job_id`, `name`, `users`), at most 500 rows, highest `users` first.
- **UI:** Security, "Apps with access to your users' data": name and users, from Google's report of {date}; "Google lists
  no third-party apps with access." for `NONE_LISTED`; "Could not read Google's app list on this scan." otherwise. Our
  own "AI tool" label (11-05) is dropped (ruling 433). Not a finding, not in email.
- Evidence: the raw response, as every customer report read.

## 8. Failure modes, in one place

| Read fails | Effect |
|---|---|
| Strength keys refused | `strength_read = false`; `ADMIN_NO_PASSKEY` unavailable; the admin table says "Unknown"; hygiene unchanged |
| `login_success` for one admin | that admin's methods "Could not check"; no phone sentence; the finding still stands on the counts |
| Recovery read 403 / outage | `admin_account_scan.fetched` true with every row `UNREAD`, or false if the stage threw; kind unavailable or per-seat unknown |
| DNS timeout or SERVFAIL | that status `UNKNOWN`; no gap claimed from it; finding not resolved |
| Login names unread | `FLAGGED` says part could not be read; nothing claimed for those names |
| Bands or apps unread | the line or list is not shown / "Could not read"; edition fit untouched (separate requests) |
| CSV on a tenant with no actions | the header line and column row only |

Every new stage (`AdminAccountStage`, `MailDnsStage`, `CustomerReportStage`) runs in `ScanOrchestrator` with
`stillInFlight` before it and its own try/catch recording `*_STAGE_ERROR`, after `AdminLogStage`, in that order. None
writes a verdict, a savings line or a price.

## 9. Privacy, DPA, the data inventory and the held justification

`docs/DATA-INVENTORY.md` gains: the three `seat_hygiene` columns; `admin_account_scan`/`admin_account_fact` (for admin
accounts only: sign-in protection counts, the second-step methods seen in 30 days and the last phone-code sign-in time;
for super admins only: whether a recovery email and phone are set, yes/no, never the value); `mail_dns_scan` (the primary
domain's public MX, SPF, DMARC records and DKIM status); `customer_report_scan`/`authorized_app` (domain-level storage
band counts; third-party app names with user counts); the `GOOGLE_FLAGGED` events in `admin_log_event` (which account
Google warned about, the warning and when, 180 days); the new evidence rows (30 days). The privacy policy §3/§4 and the
DPA annex add, factually and dated the day the wording ships:

> **Account protection.** For admin accounts: whether 2-step verification protects them, how many passkeys and security
> keys are enrolled, and which second sign-in steps they used in the last 30 days. For super admin accounts: whether a
> recovery email and a recovery phone are set, yes or no; we never keep the address or the number.
> **Google's account warnings.** Google's warnings from its sign-in log (a leaked password, a hijacked or disabled
> account, a suspicious sign-in, a government-backed attack): which of your accounts, which warning and when; kept 180
> days. **Mail DNS.** Your primary domain's public MX, SPF, DKIM and DMARC records, looked up through our hosting
> provider's DNS resolver. **Storage and apps.** Google's counts of users by storage use, and the names of third-party
> apps with access to your users' data with how many users each has, never who.

Held for the next scope request, in `docs/OAUTH-VERIFICATION.md` beside the admin-log wording (owner's decision
2026-11-19 covers it; nothing is saved in the console now): `admin.reports.audit.readonly` item (5) "the `login` log's
account warning events and, for admin accounts only, which second sign-in step their successful sign-ins used, to show
Google's warnings and how admin accounts are protected"; `admin.reports.usage.readonly` "…2-step verification protection
and enrolled passkey and security key counts; the domain's storage-use band counts and its list of third-party apps with
user counts"; `admin.directory.user.readonly` "…and, for super admins only, whether a recovery email and phone are set
(presence only, the values are never stored)".

## 10. Testing: the stub, and what only live Google settles

**Unit tests pin:** the strength classification and every unknown path; the probe dropping the keys; method parsing and
the 25-admin cap; the recovery reduction (a fixture recovery phone and email appear in no table, no evidence row, no log
line, no DTO: `RecoveryPrivacyTest`); `MailDnsJudge` over every status, TXT concatenation, the DMARC walk, NXDOMAIN vs
SERVFAIL; `DnsJavaResolver` result mapping against dnsjava `Lookup` results; the `FLAGGED` bits, "new on S" and the
admin/login partition; the CSV columns, injection on every column, tenant scoping, the 404 with actions off, the cap
line; the band and app parsers over every malformed shape; and that no new stage changes a savings figure or a verdict.

**The e2e stub** gains: the three strength parameters in the Accounts report (`admin@` 1 passkey, `carol@` 0/0 with 2SV)
and scenario `reject-strength-keys`; `GET /admin/directory/v1/users/{id}` honouring `fields` (`admin@` both set with a
fake `+15550100100`, `carol@` neither) and `recovery-refused` (403); `applications/login` for the ten names and
`login_success` per user (`carol@`: `password`,`idv_preregistered_phone`), refusing any other `eventName` but the
forwarding one; fixture warnings `suspicious_login` on `bob@`, `account_disabled_password_leak` on `small@` (suspended),
`scenario/next` adding `gov_attack_warning` on `alice@`; the customer report with the band parameters and an
`authorized_apps` list of three apps, scenarios `apps-odd-shape` and `bands-refused`; `FixtureDnsResolver` answering
`e2e.example` with Google MX, SPF `~all`, no DMARC, no DKIM, and scenarios `dns-clean`, `dns-unknown` (every query
`Unknown`). `docs/E2E.md` gains step 12: the log shows 52 audit names, exactly one `login_success` per admin and one
recovery `users.get` per super admin; `/__e2e/status` gains `recoveryValueStored`, true if the fixture's fake recovery
number or address appears in any table or evidence row, and it must be false; Security's admin table, mail authentication card, flagged section and app
list with each state; `MAIL_DNS_GAP` and its review; `dns-clean` resolving it, `dns-unknown` keeping it; the briefing's
`FLAGGED` line on the second scan and its absence on a third; the storage line; the CSV download opened in a
spreadsheet; `/__e2e/status` clean.

**Checked live, on the owner's tenant, before deploy** (the stub proves our requests, not Google's answers):

1. The three strength parameters come back for the owner's admin account, and what `is_2sv_protected` says against
   `is_2sv_enrolled`.
2. `login_success` carries `login_challenge_method` as `multiValue` (or `value`), and which value a phone code gives;
   until seen, the "Code sent to a phone" words apply only to `idv_preregistered_phone` and `idv_any_phone`.
3. `users.get` with the mask returns the recovery keys to the connected super admin, and omits them when unset. Read **Checked 2026-11-20 (APIs Explorer, the owner's super admin, `admin.directory.user.readonly` only, `fields=primaryEmail,isAdmin,recoveryEmail,recoveryPhone`): both keys returned, non-empty, for a super admin who has them set; values not recorded.**
   presence only; nobody copies the reply anywhere.
4. The `authorized_apps` payload's real shape, and the band parameters' presence.
5. The DNS answers for `workspaceradar.com` from the Lightsail resolver match a public lookup.
6. Whether `account_*` events name the user in `affected_email_address` or `actor.email` (both are matched).

**Rollback after a scan on this release** (Batch B review): the previous release reads three things this release writes with
enums it does not know, and each throws on the first unknown value, so the rows go first, in one transaction, then the jar:

```sql
begin;
-- FindingRepository reads agent_finding.kind with FindingKind.valueOf.
delete from agent_finding where kind in ('ADMIN_NO_PASSKEY', 'SUPER_ADMIN_NO_RECOVERY', 'MAIL_DNS_GAP');
-- Their reviews parse (kind REVIEW, a string key), but would point at findings that no longer exist; Home would show them
-- with nothing behind them.
delete from agent_proposal where kind = 'REVIEW'
  and split_part(proposal_key, '|', 4) in ('ADMIN_NO_PASSKEY', 'SUPER_ADMIN_NO_RECOVERY', 'MAIL_DNS_GAP');
-- AgentBriefingRepository deserialises agent_briefing.text's leads as Map<BriefingPart, String>: a FLAGGED key throws.
-- A deleted row is written again from the scan's facts the next time Home or a briefing asks for it.
delete from agent_briefing where text -> 'leads' ? 'FLAGGED';
-- AdminLogRepository reads admin_log_event.event_group with AdminLogGroup.valueOf.
delete from admin_log_event where event_group = 'GOOGLE_FLAGGED';
-- Cosmetic, left as it is: admin_log_scan.read_events, unread_events and not_readable_events also name the ten login
-- warnings. The previous release reads them as text and throws on none, but counts them as admin-log names, so a scan whose
-- sign-in log was refused may say part of the admin log could not be read.
commit;
```

Not needed: `agent_message.facts` (a frozen `BriefingFacts` with a `flagged` field) parses, since Spring's `ObjectMapper` ignores
an unknown property, and `parts()` is computed, not stored; a queued email rendered again by the old release simply has no
warnings line. The V44 tables and columns are unknown to the previous release, which never reads them; `scan_evidence` rows
with `api = 'dns'` show in its evidence drawer as an unlabelled API. V44 itself is not undone (expand-only).

## Decided against

- **An SMS-only finding.** No usage parameter says which methods are enrolled; a phone code seen in 30 days is a fact,
  not proof the admin has nothing better, so it is a sentence on `ADMIN_NO_PASSKEY`, never a kind of its own.
- **Recovery details in the users listing.** Widening `listUsers`' mask would fetch every user's recovery phone into
  memory and evidence to use a few booleans.
- **A finding per account warning, or Alert Center** (#18): past facts, and the scope is "See and delete".
- **Following SPF includes, evaluating the lookup limit, DNSSEC validation, other selectors, secondary domains and
  aliases.** Each needs more queries or guesses than one hygiene finding should make; each is stated as unknown.
- **DoH or a third-party DNS API.** A new recipient of customer domain names.
- **Per-user storage percentages** (`accounts:used_quota_in_percentage`): Google's band counts answer the question
  without anyone's figure.
- **The `token` log for the app list** (#21 later), the "AI tool" label, and new Ask Radar chips for these facts.
- **Google's raw bodies in the CSV:** JSON in a cell breaks spreadsheets past 32 767 characters; the action id leads to
  them in Activity.
