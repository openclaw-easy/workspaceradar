# Data inventory: what this product stores, where, for how long, and why

This is the **factual input for a privacy policy**, derived from the code and the schema. It is
**not** a privacy policy. A privacy policy also needs the operating entity, a contact address,
a legal basis for each purpose and governing law. Those are business and legal decisions, and
none of them is made here.

Every row below points at the code or migration that makes it true. If you change one of those
files, this document is out of date until you update it. A privacy policy built on a stale
inventory makes claims that are no longer true, which is Rule 9 applied to legal text.

*Derived from `backend/src/main/resources/db/migration/` (V1–V54) and the classes named below;
re-checked 2026-11-21 for Google's alerts, the groups audit, phones and tablets and data transfers, merged to `master` (2918125e) and
deployed 2026-11-22, all four flags off, the owner's tenant in each preview list, the five new scopes not yet on Google's consent
screen (re-checked 2026-11-22 after the final review: the transfer grant's return now carries `?grant=DATA_TRANSFER`, and the rollback
files clear their own pending grant marks; nothing stored changed) (`ALERT_CENTER_ENABLED`; V51: `alert_center_scan`, `alert_center_alert`; the new optional scope `apps.alerts`, asked only from
Security; per alert only, no address kept; `GROUPS_AUDIT_ENABLED`; V52: `groups_audit_scan`, `groups_audit_group`; two new optional
scopes, `admin.directory.group.readonly` and `apps.groups.settings`, read only; no member address or outside person kept, only counts
and domains; three `agent_finding` kinds naming groups, up to 500 group addresses each to carry them across capped reads;
`MOBILE_DEVICES_ENABLED`; V53: `mobile_device_scan`, `mobile_device_seen`; one new optional read-only scope,
`admin.directory.device.mobile.readonly`, asked incrementally; per device no identifier and no address kept; and
`DATA_TRANSFER_ENABLED`; V54: `data_transfer`, `action_evidence.more_calls`; one new scope, `admin.datatransfer`, asked only at the
first approved transfer; the fourth Google write; no file, folder, event or calendar name kept);
re-checked 2026-11-21 for the token log merged and deployed 2026-11-21, off (`TOKEN_LOG_ENABLED`; V49: `token_log_scan`,
`token_log_app`; the `token` audit log under the held `admin.reports.audit.readonly`, no new scope; per app only, no address kept);
re-checked 2026-11-21 for the daily admin-log read merged and deployed 2026-11-21, off (`ADMIN_LOG_POLL_ENABLED`;
V50: `admin_log_poll`, `admin_log_event.alerted_on`, the `ADMIN_ALERT` routine; the same `admin` and `login` names under the held
`admin.reports.audit.readonly` over a short window, no new scope and no new personal data category);
re-checked 2026-11-21 for Drive sharing on branch `drive-sharing-2026-11`, not deployed, off (`DRIVE_SHARING_ENABLED`; V48: `drive_sharing_scan`,
`drive_sharing_owner`; the `drive` audit log and its coverage probe under the held `admin.reports.audit.readonly`, no new scope);
re-checked 2026-11-21 for scheduled approved actions on branch `scheduled-actions-2026-11`, not deployed (V47: eight `agent_proposal` and five
`action_evidence` columns holding dates, a time zone, a plan type and times; no new personal data category and no new email address);
re-checked 2026-11-20 for the hook's marker on branch `hook-marker-2026-11`, not deployed (V46: `scan_job.agent_reconciled_at`, a timestamp, no personal data);
re-checked 2026-11-20 for the hygiene extras on branch `hygiene-extras-2026-11`, not deployed (V44: three `seat_hygiene` columns,
`hygiene_scan.strength_read`, `admin_account_scan`, `admin_account_fact`, `mail_dns_scan`, `customer_report_scan`, `authorized_app`,
the `GOOGLE_FLAGGED` admin-log group; the recovery read, the admins' sign-in log, the account warnings, public DNS, the CSV export);
re-checked 2026-11-20 for the settings audit on branch `settings-audit-2026-11`, not deployed (V45: four tables, three optional read scopes, `scan/SecurityReadStage.kt`);
re-checked 2026-11-05 for the leaver check on branch `agent-findings-2026-11`, not deployed (V37 `seat_leaver_storage`, the one-user storage reports, three new `agent_finding` details);
re-checked 2026-11-03 for the review fixes (V30 `seat.is_admin`, V31 and V32 two more `action_evidence` facts, V33 `billing_account.period_price_lookup_key`, V34 `tenant.abandon_warned_at`, V35 `agent_message.names_seats`, the warning before deletion, the `wr_app` cookie, the `.env` row, Google writes in §4);
re-checked 2026-10-31 for agent step 2 (V28 a unique index, V29 `action_evidence` and two `agent_proposal` columns) and V27 (the two digest tenant columns dropped), and 2026-10-28 for agent step 1 (V24 agent core, V25 the change digest dropped, V26
sessions in Postgres); before that, last checked against the code on 2026-10-06, after the GA4 funnel and consent-banner changes
(`340d7b3`, `2af25be`, `511274a`, `55eb902`) and the paid-seat, forwarding and edition features
(V15–V17). The privacy policy, terms, support page, DPA and Impressum built from this inventory
are in `docs/legal/`, served live and final since 2026-10-05.*

---

## 1. What we ask Google for

Requested in `auth/OAuthScopes.kt`. None is a restricted *content* scope (Gmail, Drive,
Calendar), which `ArchitectureTest` enforces at build time. The original six are sensitive-tier.
`admin.reports.audit.readonly` (added with the growth features) is sensitive too: the GCP console
lists it so, checked 2026-10-05. So is `admin.directory.user` (the write scope, below), checked in
the console on 2026-10-31, when it was added to the consent screen. Google's list of restricted
scopes, checked 2026-09-27 (support.google.com/cloud/answer/13464325), contains no `admin.*` scope.

| Scope | What it lets us read | Read-only? |
|---|---|---|
| `admin.directory.user.readonly` | The user list, restricted with `fields=` to id, primary email, suspended, archived, org unit path, creation time, last sign-in time, the two admin flags (`isAdmin`, `isDelegatedAdmin`), whether Google says the account ever completed a first sign-in (`agreedToTerms`) and whether it must change its password at next sign-in (`changePasswordAtNextLogin`); no names, phones, addresses or other profile fields. **For super admin accounts only** (at most 20 a scan, spec 2026-11-20 §2): one `users.get` each with `fields=id,recoveryEmail,recoveryPhone`, reduced **inside the client, before anything else sees it**, to whether each is set (`RecoveryEvidence`): the recovery address and number are never stored, logged, put in an evidence row or shown; the evidence copy reads `[present]` or `[absent]`, and whether each key was in Google's answer at all (`keysReturned`, true or false, never a value). The listing's mask is not widened, so nobody else's recovery details are ever requested | **Yes** |
| `admin.reports.usage.readonly` | Per-user usage reports, restricted with `parameters=`: when each person last signed in and last used Gmail and Drive, when each person last read mail in a mail app over IMAP or POP, or in Gmail on the web (three timestamps, no content and no client name; spec 2026-11-19 §1), counts of emails sent and received, Drive items created and Chat activity; for the Security screen, account facts (2-step verification, admin role count, third-party app count, password strength and length compliance, less secure app access) and, when Google accepts them (probed first), whether 2-step verification protects the account (`accounts:is_2sv_protected`) and how many passkeys and security keys are enrolled (counts only, never which keys; spec 2026-11-20 §1). For **suspended accounts that hold a licence only**, each account's own used storage (`accounts:used_quota_in_mb`), one request per account and at most 200 accounts a scan (§2); no other user's storage is asked for. And customer-level reports, each a request of its own: the domain's pooled storage used and available (`accounts:used_quota_in_mb`, `accounts:total_quota_in_mb`); Google's counts of users by storage use (under 50 %, 50 to 80 %, 80 % or more of their quota; counts only, nobody's figure); and the list of third-party apps with access to users' data (`accounts:authorized_apps`: each app's name and how many users it has, never who; Google's `client_id` is in the raw response) | **Yes** |
| `admin.reports.audit.readonly` | Three activity logs, each restricted with `fields=` so no IP address is returned or stored. **Gemini in Workspace apps:** **when** each Gemini add-on holder used Gemini (event count, latest time); never prompts or content; read only when someone holds the add-on. **Login, `email_forwarding_out_of_domain` events, last 180 days:** who turned on forwarding outside the domain, when, and the destination address, whose local part is blanked before anything is kept (`HttpGoogleWorkspaceClient.redactForwardingAddresses`). **Vault, last 180 days:** whether any event exists (`maxResults=1`, `fields=items(id/time)`). **Admin, 42 named events (`activities.list` `applications/admin?eventName=X`, one name per request), last 180 days (settings 35):** who did which listed admin action to which account and when; for app, Gmail and email settings, their names (never values); for sign-in and licensing settings (`ENFORCE_STRONG_AUTHENTICATION`, `ALLOW_STRONG_AUTHENTICATION`, `WEAK_PROGRAMMATIC_LOGIN_SETTINGS_CHANGED`, `UPDATE_DYNAMIC_LICENSE`, `CHANGE_LICENSE_AUTO_ASSIGN`), the short old and new value (cut to 120 characters; `CHANGE_LICENSE_AUTO_ASSIGN` keeps only its new value); data transfer app names; outside destinations as domains; `fields=` restricted, so no IP address. `ROLE_NAME` is read only to note the super admin role (`superAdminRole`), never kept. Reduced to the whitelist before recording (`AdminLogParameters.details`; the evidence copy is rebuilt by `AdminLogEvidence.rebuild`, ruling 238). **Login, Google's ten account warnings (spec 2026-11-20 §4), last 180 days**, one name per request as the admin names: which of the customer's accounts Google warned about (`affected_email_address`, else the actor), which warning and when; no other parameter, no IP address. **Login, `login_success`, for admin accounts only** (at most 25 a scan, the last 30 days, one listing per admin, `fields=` without `ipAddress` or `actor`): the time of each sign-in and which second step it used (`login_challenge_method` only; `SignInMethodEvidence.rebuild` drops `login_type`, `is_suspicious` and every other parameter before recording). **Drive, eight sharing event names (Drive sharing spec 2026-11-21, only with `DRIVE_SHARING_ENABLED`):** `activities.list` `applications/drive?eventName=X`, one name per request (`publish_change`, `shared_drive_membership_change`, `change_document_visibility`, `change_document_access_scope`, `change_user_access` and the three `_hierarchy_reconciled` names), the last 30 days, `fields=nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value,boolValue,multiValue)))` (no IP address, no `ownerDomain`, no profile id), at most 10 pages a name, 40 a scan and 120 seconds: which of the customer's accounts (or, for a shared drive item, which account changing it) made files public on the web, published them, made them shareable with anyone who has the link, or shared them with people or domains outside the domain, and which outside people were added to shared drives. Google sends each file's title and id as parameters (a mask cannot select parameters): the title is dropped before anything is recorded, the id is held in memory for the length of the read only (`DriveSharingEvidence`, `DriveLogEvents.PARAMETERS`). **The coverage probe:** at most 9 seats' own Drive events (`users/{email}/applications/drive`, `maxResults=100`, one page each), only when the main read shows no file owned by anyone on their SKU, to tell whether Google logs that edition at all; only each event's time and whether the file was the seat's own are kept. **Token, three event names (token log spec 2026-11-21, only with `TOKEN_LOG_ENABLED`):** `activities.list` `applications/token?eventName=X`, one name per request (`request`, `revoke`, `authorize`), the last 30 days, `fields=nextPageToken,items(id(time,uniqueQualifier),actor(email,callerType),events(type,name,parameters(name,value)))` (no IP address, no profile id, no `scope_data`, no scope list), at most 5 pages a name, 12 a scan and 60 seconds: which apps people asked to be allowed, gave access to, or had access removed from, with how many people and when. The requester's and the actor's addresses arrive and become per-read ordinals inside the client (`TokenLogEvidence`); no address, scope or `scope_data` is kept, in a table or in the evidence (`TokenLogEvents.PARAMETERS`). The evidence keeps per event Google's time and `uniqueQualifier`, `actor.callerType`, the event type and name, `app_name` (addresses masked), `client_id`, `client_type`, `app_request_info` and the per-read ordinal `radarPerson`. The scope is requested from **every** domain at consent (`OAuthScopes.SENSITIVE`, optional to grant). | **Yes** |
| `apps.licensing` | Which licence (SKU) each user holds, for the Workspace editions, the Gemini add-ons and the other add-on products (Archived User, Vault, Voice, AppSheet, Cloud Identity Premium, Chrome Enterprise Premium, Meet Global Dialing, Assured Controls, Chat Interoperability, Colab, Additional Storage) | **No. Google offers no read-only licensing scope.** Documented by Google as "read/write". |
| `admin.directory.user` | **Not requested at present:** suspensions are off (`AGENT_SUSPENSIONS_ENABLED`, default `false`) until Google has verified this scope, and `/oauth2/grant` answers 404; it would come back only after a separate review of that scope, none planned at present. As built: **a write scope, requested later and only for an approved suspension.** The one thing we write with it is a user's `suspended` flag (`PUT /admin/directory/v1/users/{id}`, body `{"suspended": true}` or `{"suspended": false}`), when the admin approves suspending a user, or undoes it. Not requested at connect: the Connect screen asks for the seven scopes above. It is requested incrementally (`GET /oauth2/grant`, `include_granted_scopes=true`) the first time an admin approves a suspension, from a signed-in session and only by the account that connected the domain; the callback refuses any other account or domain and revokes the token it was handed (unless that account is another domain's connecting admin, whose own grant it must not kill). The user list is still read with `admin.directory.user.readonly`. Granted scopes are stored on `oauth_credential`; the executor checks for it before every suspension | **No. Writes the `suspended` flag only.** Releasing and re-assigning a licence use `apps.licensing`, already requested at connect |
| `admin.datatransfer` | **Optional, incremental, data transfers (spec 2026-11-21), only with `DATA_TRANSFER_ENABLED` (or its preview list) and approved actions on.** Asked only when an admin approves their first transfer of a suspended leaver's files (`GET /oauth2/grant?feature=DATA_TRANSFER`), never at connect. Used for four calls, each for one transfer the admin approved: `applications.list` (which applications the domain can transfer: application ids, names, parameter names); `transfers.list?oldOwnerUserId=` (the leaver's earlier transfers: ids, the two users' Google ids, application ids, statuses, request times); `transfers.insert` (the write below); `transfers.get` (where that transfer stands). Google's answers carry no file, folder, event or calendar name | **No. Writes one data transfer per approval:** `POST /admin/datatransfer/v1/transfers` with the leaver's and the recipient's Google ids and the applications (Drive with `PRIVACY_LEVEL` `PRIVATE`,`SHARED`; Calendar with `RELEASE_RESOURCES` `TRUE` when the admin ticks it). It moves ownership of the leaver's files and cannot be undone |
| `openid`, `email`, `profile` | The signing-in admin's identity | n/a |
| `admin.directory.group.readonly` | **Optional, incremental, groups audit (spec 2026-11-21).** Asked only from Security's "Groups", "Allow in Google" (`GET /oauth2/grant?feature=GROUPS_READ`), never at connect, and only while `licencereclaim.groups-audit.enabled` (or its preview list) is on. `groups.list` (`customer=my_customer`, `fields=nextPageToken,groups(id,email,name,directMembersCount)`, at most 25 pages) and, for the first 200 groups, `members.list` (`fields=nextPageToken,members(id,email,role,type)`, at most 5 pages a group, 300 a scan). Each member is reduced in memory to its id (only to match one of the domain's own accounts), role, type and **the domain of its address**; every listed group's id and domain are held in memory only, to tell our own member groups from outside ones; the address and id are never stored | **Not yet** |
| `apps.groups.settings` | **Optional, asked with the one above.** Google words it "view and manage the settings of a G Suite group" and offers no read-only variant: the product calls only `groups.get` (`alt=json`, `fields=email,whoCanJoin,whoCanViewGroup,whoCanViewMembership,whoCanPostMessage,allowExternalMembers`), once per examined group; never `update` or `patch` (`ArchitectureTest`) | **Not yet** |
| No scope: **public DNS** (spec 2026-11-20 §3) | The primary domain's public MX, SPF, DMARC and DKIM (selector `google`) records, looked up once a scan through the hosting provider's resolver (on Lightsail, AWS's VPC resolver; AWS is already the sub-processor); no DNS-over-HTTPS or third-party DNS service, so nobody new learns the domain name | n/a |
| `cloud-identity.policies.readonly` | **Optional, incremental, settings audit (spec 2026-11-20).** Asked only from Security's "Allow Radar to read settings" (`GET /oauth2/grant?feature=SECURITY_READ`), never at connect, and only while `licencereclaim.security-reads.enabled` (or the preview list) is on for the domain (`FeatureGates.securityReads`). `GET cloudidentity.googleapis.com/v1/policies`, one request per setting type of ten (`PolicySettings.TYPES`: 2-step verification enrollment, enforcement and allowed methods; Gmail auto-forwarding, IMAP, POP; unconfigured third-party apps; Drive external sharing; Marketplace access and allowlist), `filter=setting.type.matches('^(settings/)?{type}$')`, `pageSize=100`, `fields=nextPageToken,policies(name,policyQuery(orgUnit,group,query,sortOrder),setting(type,value),type)`, at most 5 pages a type, at least 1.1 s apart, the whole read stopped after 90 s (`HttpGoogleWorkspaceClient.getPolicies`). The values come back whole for those types (an allowlist's app ids, an IMAP restriction's client ids); the query can name a group or a licence SKU | **Yes** |
| `admin.directory.orgunit.readonly` | **Optional, asked with the one above.** `orgunits.list` once a scan, `type=ALL_INCLUDING_PARENT`, `fields=organizationUnits(orgUnitId,orgUnitPath,parentOrgUnitId)`: never a description | **Yes** |
| `admin.directory.rolemanagement.readonly` | **Optional, asked with the two above.** `roles.list` (`fields=nextPageToken,items(roleId,roleName,isSystemRole,isSuperAdminRole)`) and `roleAssignments.list` without `userKey` (`fields=nextPageToken,items(roleAssignmentId,roleId,assignedTo,assigneeType,scopeType,orgUnitId,condition,expirationDetails)`), `maxResults=100`, at most 20 pages each; never privileges or descriptions. `assignedTo` is a user's, a group's or a service account's Google id | **Yes** |
| `apps.alerts` | **Optional, incremental, Google's alerts (alert center spec 2026-11-21).** Asked only from Security's "Allow Radar to read Google's alerts" (`GET /oauth2/grant?feature=ALERT_CENTER`), never at connect, and only while `licencereclaim.alert-center.enabled` (or its preview list) is on for the domain (`FeatureGates.alertCenter`). Google describes it as "See and delete your domain's alerts" and offers no read-only variant; Radar calls **only** `GET alertcenter.googleapis.com/v1beta1/alerts` (`alerts.list`), never `get`, `delete`, `undelete`, `batchDelete`, `batchUndelete`, `feedback` or `settings` (`ArchitectureTest`). One listing per scan: `filter=createTime >= "{30 days before the scan}"`, `orderBy=createTime desc`, `pageSize=100`, `fields=nextPageToken,alerts(alertId,createTime,type,source,deleted,metadata(status,severity))`, at most 5 pages and 30 seconds, no `customerId` (`HttpGoogleWorkspaceClient.getAlerts`). Each alert's `data` (which names the people and devices involved), its assignee, its investigation link and its etags are never asked for, and are dropped again before anything is recorded if Google sent them (`AlertCenterEvidence.rebuild`) | **No.** Radar never deletes, restores or changes an alert, though Google's permission would allow it |
| `admin.directory.device.mobile.readonly` | **Optional, incremental, phones and tablets (mobile devices spec 2026-11-21).** Asked only from Security's "Allow Radar to read phones and tablets" (`GET /oauth2/grant?feature=DEVICES_READ`), never at connect, and only while `licencereclaim.mobile-devices.enabled` (or its preview list) is on for the tenant. `mobiledevices.list` once a scan, `projection=FULL` with `fields=nextPageToken,mobiledevices(resourceId,email,model,os,type,status,lastSync,deviceCompromisedStatus,encryptionStatus)`, at most 30 pages of 100 and 60 seconds: per device its owner addresses (matched to seats in memory, never kept), type, model, operating system, status, last sync time and Google's compromised and encryption status. Google's resource id is used in memory only, to count a device once. The recorded page keeps eight of the nine fields (not the resource id), and an owner address that is none of the scan's users only as `***@domain` (ruling 1028). **Never asked for:** IMEI, MEID, serial number, hardware id, device id, Wi-Fi MAC address, network operator, other accounts on the device, installed apps, user agent, build or kernel versions. Never `mobiledevices.action` or `delete` (`ArchitectureTest`) | **Yes** |

**About `apps.licensing`.** The permission Google shows is "view and manage", but the product
never uses the manage half except for an approved action (agent step 2, built 2026-10-31, only
with `AGENT_ACTIONS_ENABLED=true`, which is on in production since 2026-10-31; no Google write had
run live by that evening). `google/HttpGoogleWorkspaceClient.kt` (scans) only issues `GET`
requests. The mutating calls live in `google/write/` and are exactly four (§1): `DELETE` a licence
assignment (release), `POST` a licence assignment (re-assign, the undo of a release), `PUT` a
user's `suspended` flag and, since 2026-11-21 behind `DATA_TRANSFER_ENABLED` and under its own scope, `POST` a data
transfer (`transfers.insert`, which cannot be undone). `ArchitectureTest` allow-lists exactly those and lets only
`agent/ActionExecutor.kt` reference the writer, which runs only for a proposal an admin approved. The Connect screen says this
before the admin reaches Google's consent screen.

**Never requested:** the contents of Gmail, Drive, Calendar or any other user content.

---

## 2. What we store

Postgres. Every tenant-scoped table cascades on `tenant` deletion (`on delete cascade`).

| Table | Personal data in it | Why |
|---|---|---|
| `tenant` | Google customer id, primary domain; the admin's declared plan and renewal date; the admin's declared **billing currency** (`EUR`, `USD` or `GBP`; `EUR` until changed, `PUT /api/v1/tenant/currency`, since 2026-09-30); whether weekly monitoring is on; when an admin last opened the app (`last_admin_seen_at`, §3) and when the one warning before the deletion for inactivity went out (`abandon_warned_at`, V34); for a paying domain, since when Google has refused its grant at the daily check (`google_refused_since`, V39) and whether the one email about billing ending over it is still to send (`grant_loss_notice_pending`, V39; `scan/WithdrawnGrantBilling.kt`); for the agent (V24): the declared time zone, when the one sample briefing was sent, and whether the agent's emails may name people (`names_in_email`, off by default) with **who switched it and when** (`names_in_email_set_by`, an admin's email) | Identify the connected Workspace domain |
| `oauth_credential` | **Signing-in admin's email**; **refresh token, encrypted at rest (AES-GCM, `auth/TokenCipher.kt`; bound to its tenant as associated data, with a key id so the key can be rotated)**; granted scopes | Scan the domain again without a new sign-in, including the **weekly monitoring rescan** (the setting is on by default, the admin turns it off on the History screen, `tenant.monitoring_enabled`; a free domain gets no rescan once charges apply, `MonitoringScheduler`); run an approved change; warn the connecting admin before the deletion for inactivity (§3) |
| `seat` | **Every user's** Google id, **email**, org unit, suspended/archived flags, whether the Directory says they are an administrator (V30), account creation time, **last sign-in time**, whether Google says nobody ever completed a first sign-in, and whether the password must change at next sign-in (V41) | The roster being judged; an administrator is never proposed on (agent spec §4.2) |
| `seat_licence` | Which SKU each user held, per scan | Price each seat |
| `seat_activity` | Per user, per sampled date, per signal: **when they last used that app** | The dormancy evidence (Rule 2). The shared-role-mailbox view (feature 16) and the banked-savings total on History are computed from this and the other stored scan data at read time; neither has a table of its own |
| `dormancy_verdict` | Per user: the verdict, days inactive, and the signal that decided it, and the same two booleans as that scan's roster read them (V41) | The result |
| `savings_line` | Per dormant user: the cost of their licence | The savings figure |
| `scan_job` | None. Per scan: status, trigger, threshold, timestamps (since V46 also when the agent finished its checks of the scan), sampled and fetched dates, seat and unpriced counts, committed spend, whether the scan read the mail-app signals, and whether that changed from the scan before (V40); on failure `error_code` and `error_detail`, which holds only an exception class name and error code, never a message | The scan itself; every per-scan table hangs off it |
| `scan_evidence` | **Raw Google API responses**. Each call asks Google for only what it uses: users (`fields=` id, primary email, suspended, archived, org unit path, creation time, last sign-in time, admin flags), usage reports (`parameters=` the activity and account-security values used; each entry also names the user's email and Google profile id), licence assignments (user email, product, SKU), Gemini activity (`fields=` restricted, no IP address), the add-on products' listings, forwarding events (actor email, time, destination as `***@domain`), Google's account warnings (time, warning, the affected account's email; since V44), each admin's `login_success` events (**the time of each sign-in of an admin in the last 30 days** and its second-step method, nothing else), the recovery reads (`[present]`/`[absent]` and the Google id only, never a value), the storage band counts and the app list (**raw, with Google's `client_id` for each app**, as every customer report read), public DNS answers (`api = 'dns'`, `http_status = 0`: the TXT and MX records verbatim, a DKIM key replaced by its length), admin-log events (`activities.list admin {EVENT}`, and since V50 the daily read's `daily check activities.list {admin|login} {EVENT}` under the scan it was based on, whitelisted parameters only, outside addresses as `***@domain`, the customer's own accounts verbatim), Vault (event times only) and the domain's storage totals. So it holds the personal data in `seat`, `seat_licence`, `seat_activity`, `seat_hygiene`, `seat_leaver_storage`, `ai_seat` and `mail_forwarding` for every user in them, and nothing broader, except that admin-log evidence keeps `actor.email` (even an outside reseller admin, ruling 239) and `USER_EMAIL`, `DESTINATION_USER_EMAIL` and a rename's `NEW_VALUE` verbatim, also for an account that matches no seat. Used storage appears only in the one-user responses for suspended accounts holding a licence (`LeaverStage`), each naming that account alone; if Google ever answered such a request naming anyone else, a short note is kept in place of its body (`HttpGoogleWorkspaceClient.keptOnlyIfAbout`). With the settings audit's grant (V45, optional): the policy listings (setting values for the ten types, `policyQuery` with unit ids and any group or licence clause), the org unit listing (id, path, parent) and the role listings (role ids and names, each assignment's `assignedTo`: a user's, group's or service account's Google id), one row per page, restricted by the `fields=` masks in §1. With Drive sharing on (V48): one row per page of each Drive event name, rebuilt before recording (`DriveSharingEvidence.rebuild`): only the events a count rests on, with the page's event totals; each event's time, Google's key, the actor's caller type, the actor and owner verbatim when they are the customer's own accounts, otherwise `***@domain` (a shared drive owner as `[shared drive]`), the whitelisted parameters cut to 120 characters, the file as a per-scan ordinal (`radarFile: "f1"`), **no file title, no file id, no shared drive name or id**; the coverage probe's row keeps each event's time and `radarOwnFile` only Groups audit (V52): `groups.list` as masked (group ids, addresses, names, counts); `groups.get` as masked (the six setting values); `members.list` **rebuilt** to each member's role, type and address domain, with no address and no id; Groups errors as code, status and reasons only. | Rule 9: a figure traceable to the responses that produced it |
| `ai_scan` | None. Whether the AI add-on listing and activity log were read, and the window | Show "could not check" as unknown, never as "none" |
| `ai_seat` | Per Gemini add-on holder (keyed to `seat`): the add-on SKU, the verdict, **Gemini event count and last-used time**, when our scans first saw them hold the add-on, and the add-on's monthly price with its currency and provenance (repriced in the new currency when the admin changes it) | The AI seat view. Only counts and a timestamp are kept from the activity log; the per-event records are not stored outside `scan_evidence` |
| `addon_scan` (V42) | None: per scan, whether the add-on read ran and which products it could not read | Unknown is never "none" (spec 2026-11-19 §3). Deleted with its scan, and with the tenant on disconnect |
| `addon_licence` (V42) | Per user and scan: **which add-on licence they hold** (product, SKU, Google's name) and its price with provenance | The add-on view, `ADDON_ON_IDLE_SEAT`, an approved release of an add-on. Deleted with its scan, its seat, and the tenant on disconnect |
| `security_read_scan` (V45) | None: per scan, whether the org units, the settings and the roles were read, not granted, refused or failed, and which setting types were read, unread or not readable | Unknown is never "fine" (spec 2026-11-20 §1.7). Deleted with its scan, and with the tenant |
| `org_unit_seen` (V45) | The org unit tree as the scan read it: Google's unit id, the unit's **path** (text an administrator typed, at most 500 characters) and parent id | To place each setting and each person (a seat's unit is its Directory path) |
| `setting_verdict` (V45) | Per check (six) and unit: RISKY / OK / UNKNOWN, its source (policy, documented default, evidence, none), `facts` (whitelisted reduced values: booleans and enum values, `enforced_from` as a date, counts of allowlisted apps and OAuth mail clients, never their ids; at most 2,000 bytes), the counts of group or licence rules, the reason an unknown is unknown | The Security screen's settings table and the settings findings |
| `role_assignment_seen` (V45) | Per admin role assignment: the role's display name (at most 100 characters; a custom role's name is text an administrator typed), whether it is a system or the super admin role, the holder **as a seat id** (a USER matched to a seat), or only `GROUP` / `UNMATCHED` with no id; for a group a per-scan ordinal (1, 2, ... within the scan, never Google's id or anything derived from it, ruling 540); the unit id it is limited to, whether it has a condition, its expiry | Security's role names and "Admin roles" list, Ask Radar's "Who can administer the domain?", the `ADMIN_ROLE_VIA_GROUP` finding |
| `groups_audit_scan` (V52) | None about a person: per scan, whether the group list, the settings and the members were read (`READ`, `PARTIAL`, `NOT_GRANTED`, `NOT_ENABLED`, `PERMISSION_DENIED`, `FAILED`), reason codes, how many groups were listed and examined and how many had their settings and members read, and the **group addresses** an open groups finding named that the scan's complete list no longer has (at most 500) | Unknown is never "fine" (groups audit spec §3). Deleted with its scan and with the tenant |
| `groups_audit_group` (V52) | Per scan and per examined **group** (organisation data): its address and name, Google's direct member count, six setting values (who can join, view the group, view its members and post; whether outside members are allowed), how much of its member list was read, counts of members, owners, owners who left and **outside members**, at most five **outside domains** (the rest counted), and the **seat ids** of the domain's own suspended or archived users who are still members. **Never stored:** a member's address or Google id, any outside person, a group's description or aliases | Security's "Groups" and the three groups findings. Deleted with its scan and with the tenant |
| `admin_log_poll` (V50) | None about a person: per tenant, today's claimed daily read of the admin and login logs (admin-log poll spec 2026-11-21 §2.3: the day, the scan it was based on, a reason code when it was not stored) and, apart, the last read that was stored (its day, its scan, its window, and which event names it read, could not read, or Google refused) | The "Since this scan" rows on Security and Home's daily-check line. One row per tenant, replaced each day; deleted with its base scan and with the tenant |
| `admin_log_scan` (V43) | None: per scan, when the admin-log read ran and which event names it read, could not read, or Google refused | Unknown is never "no changes" (spec 2026-11-19 admin log §1.3). Deleted with its scan, and with the tenant |
| `admin_log_event` (V43; `alerted_on` V50) | Since V50 also written by the daily read (insert-only, the same fields and the same whitelist; its own rows may name nobody until the next scan matches them, marked `provisional` until then), and `alerted_on`, the day a same-day alert counted the event. Per Google admin-log event, and since V44 per Google account warning from the `login` log (group `GOOGLE_FLAGGED`: **which of the domain's accounts Google warned about, which warning and when**; an account matching no seat keeps its own-domain address in `details.targetEmail`, ruling 456; an outside address is never kept): its name, time, **who made it and whom it concerns, by seat id** (an outside actor by its domain only), and `details` (whitelisted: an app or Gmail or email setting's name and its scope, an org unit name as scope, never their values; the short old and new value of a sign-in or licensing setting; the allowed 2-step method; a trusted app's, Marketplace app's or API client's name; scope count and, if 120 characters or fewer, the scope list; product and SKU names; a monitor's end date; outside destination domains; a data transfer's destination seat id (a mail route keeps its destination domain only); data-transfer app names; whether a role is the super admin role) | The Security timeline, the briefing's admin changes, the leaver checklist, dated reviews. **Kept 180 days (setting changes 35), then deleted** (`RetentionScheduler.pruneAdminLog`); with the tenant on disconnect |
| `drive_sharing_scan` (V48) | None about a person: per scan, whether the Drive log read ran, its window, which of the eight event names were read, cut short, unread or not readable, Google's refusal as a status and reason code (never its message), event counts, the coverage per SKU (`LOGGED`, `SILENT`, `NO_SIGNAL`, `UNREAD`), the briefing's tenant-wide new counts (`news`: counts and SKU ids only), a count of roster accounts the coverage does not speak for (`uncovered_seats`), and Google's event keys (`{time}|{uniqueQualifier}|{name}|{index}`, no file, owner or target) for the read's last hour, at most 1,000 | Unknown is never "nothing shared" (Drive sharing spec §3); "new since the last scan" without storing events (§2.5). Deleted with its scan, and with the tenant |
| `token_log_scan` (V49) | None about a person: per scan, whether the token log read ran, its window, which of the three event names were read, cut short, unread or not readable, Google's refusal as a status and reason code (never its message), event counts, per event name how many events named no app (`unattributed_requests`, `unattributed_grants`, `unattributed_revokes`), how many apps past the 200 kept | Unknown is never "nobody asked" (token log spec §3). Deleted with its scan, and with the tenant |
| `token_log_app` (V49) | Per scan and per **third-party app** (no person): Google's client ID (only when it has the shape of one) and the app's name (at most 200 characters, any address in it reduced to `***@domain`, ruling 827), how many requests, how many distinct people asked and how many requests named nobody, how many grants, how many distinct people gave access and how many grants named nobody, how many removals, and the latest date of each. **Never stored:** who asked, gave or removed access (people are counted in memory only), a scope, `scope_data` | Security's "App requests and recent access changes". Deleted 180 days after its scan's window, with its scan, and with the tenant |
| `alert_center_scan` (V51) | None about a person: per scan, whether the alert read ran (`READ`, `PARTIAL`, `UNREAD`, `NOT_READABLE`, `REFUSED`), its window, a reason code, Google's refusal as a status and reason code (never its message), pages read, alerts kept, alerts Google marked deleted (not counted) | Unknown is never "no alerts" (alert center spec §3). Deleted with its scan, and with the tenant |
| `alert_center_alert` (V51) | Per scan and per **alert** (no person): Google's alert id, its type and source (Google's names, at most 100 characters, any address reduced to `***@domain`), when it was created, its status and severity when Google gave a documented value. **Never stored:** the alert's `data` (users, devices, messages, rules), its assignee, its investigation link | Security's "Google's alerts", and the weekly briefing's and Home's alert line (counts only). Deleted with its scan, and with the tenant |
| `mobile_device_scan` (V53) | None about a person: per scan, whether the device read ran, its status (read, partial, not granted, refused, failed), a reason code (never Google's message), when it ran, how many devices and pages it read, and how many devices matched no seat (counted, never kept) | Unknown is never "no phones" (mobile devices spec §6). Deleted with its scan, and with the tenant |
| `mobile_device_seen` (V53) | Per scan and per device matched to a seat: the **seat** (Radar's own record of the account, keyed to `seat`), that account's state at the read (active, suspended, archived), the device's type, **model** and **operating system** as the device reports them (at most 80 characters each), its status, **last sync time**, and Google's compromised and encryption status. **Never stored:** any device identifier (IMEI, MEID, serial number, MAC address, Google's device or resource id), the phone number or network operator, other accounts on the device, installed apps, or the address Google lists for the device | Security's "Phones and tablets", People's count, the `DEVICE_ON_LEAVER` and `DEVICE_COMPROMISED` findings and their reviews. Deleted with its scan, and with the tenant |
| `drive_sharing_owner` (V48) | Per scan and per **file owner** (keyed to `seat`; for shared drive items **the seat that changed the sharing**; one row for owners Radar has no seat for, the address never kept): **how many files were made public on the web, published, made shareable with anyone who has the link, or shared outside the domain**, how many through a folder, how many folders, how many since restricted again, how many outside people were added to shared drives, **the outside domains** files were shared with and the outside members' domains (at most 10 each, never an outside person's address), the first and last dates of its changes, and of its open-to-anyone changes | Security's "Files shared outside your domain", `DRIVE_FILES_PUBLIC`, Ask Radar. **Never stored anywhere:** a file's name, contents or id (raw or hashed), a shared drive's name or id, an outside person's address (spec §4.1). Deleted 180 days after its scan's window, with its scan, its seat, and the tenant |
| `edition_scan` | None. Domain-level totals only: pooled storage used and available, its report date, and whether Vault was used in 180 days (`V17__edition_scan.sql`) | The edition check (feature 15); the recommendation is computed at read time |
| `forwarding_scan` | None. Whether the sign-in audit log was read for forwarding, why not, and the window | Show "could not check" as unknown, never as "nobody forwards" |
| `mail_forwarding` | Per user who turned on forwarding to an outside address in the last 180 days: **their email, the outside domain** (never the address) and the latest time they turned it on (`V16__mail_forwarding.sql`) | The Security screen's forwarding warning (feature 14). Deleted with its scan. The raw response in `scan_evidence` has the address's local part blanked before it is stored |
| `hygiene_scan` | None. Whether the account report was read, and its date | Show "could not check" as unknown |
| `seat_hygiene` | Per user: **2-step verification status** (and, since V44, **whether Google says 2-step verification protects the account, and how many passkeys and security keys are enrolled**: counts, never which), **admin role count, whether an administrator (Directory flags, else the role count), third-party app count, Google's password strength and length labels, less secure app access**, whether the account is a super admin (the Directory's flag) and, **for a super admin only, when it last signed in**, and whether the account was suspended or archived at the scan | The Security screen and the agent's super admin findings. Never a password, only Google's label about it |
| `admin_account_scan` (V44) | None: per scan, whether the admin-account read ran, why a listing could not, and how many admins and super admins were past the caps (25 and 20) | Unknown is never "none" (spec 2026-11-20 §1.2). Deleted with its scan, and with the tenant |
| `admin_account_fact` (V44) | Per **admin account** asked (keyed to `seat`): whether its sign-in log was read (`READ`, `PARTIAL`, `UNREAD`), **the second-step methods its sign-ins used in the last 30 days** (Google's values, e.g. `passkey`, `idv_preregistered_phone`), and **the time of its latest sign-in with a code sent to a phone**; for a **super admin** only: whether the recovery read answered and **whether a recovery email and a recovery phone are set, yes or no; never the address or the number** | The Security screen's admin table, `ADMIN_NO_PASSKEY` (its phone-code date) and `SUPER_ADMIN_NO_RECOVERY`. No other sign-in time and no other parameter is kept. Deleted with its scan, its seat, and the tenant |
| `mail_dns_scan` (V44) | None about a person: per scan, the primary domain, whether the lookup ran, when, and the MX, SPF, DMARC and DKIM statuses; `details` holds the SPF and DMARC records verbatim (each cut to 512 characters), up to 10 MX hosts and the gaps found, never the DKIM key. A DMARC record may name the address its reports go to, as published in public DNS | The mail authentication card and `MAIL_DNS_GAP`. Deleted with its scan, and with the tenant |
| `customer_report_scan` (V44) | None: per scan, the report date and state of the storage bands and of the app list, **Google's three counts of users by storage use**, and whether the app list was cut at 500 | Home's storage line and the app list's state; unknown is never "no apps". Deleted with its scan, and with the tenant |
| `authorized_app` (V44) | None about a person: per scan, each third-party app's **name** (as Google gives it, cut to 200 characters, or none) and **how many users** have granted it access; never who, never Google's `client_id`; at most 500 | Security's "Apps with access to your users' data". Deleted with its scan, and with the tenant |
| `seat_leaver_storage` (V37) | Per **suspended user holding a licence** only, at most 200 per scan (keyed to `seat`): **how many MB of storage the account used** (`accounts:used_quota_in_mb`) and the report's date. Never for an active account, an archived account or a suspended account with no licence. No row for a user Google did not report, whose call failed, whose value was not a whole number of MB or was negative, or who was past the 200: no row is unknown, never zero. No file name, no content | The leaver check (`scan/LeaverStage.kt`, spec 2026-11-05 §5): the release of a suspended account's licence says what it holds before the account is deleted. Deleted with its scan, and with the tenant on disconnect |
| `tenant_sku_price_override` | The price an admin declared, and **who declared it (their email)** | Price correction, with attribution. Always in the tenant's currency: changing the billing currency **deletes every override in another currency**, attribution included (`SavingsRecomputeService.changeCurrency`, `SkuPriceRepository.deleteOverridesNotIn`) |
| `tenant_sku_commitment` | None. Per SKU: how many seats the admin says they pay for, from their invoice, and when they said so (no admin email; `V15__tenant_sku_commitment.sql`) | Paid but unassigned seats (feature 13). Deleted with the tenant |
| `billing_account` | None. Per Google customer id (not per tenant, and **not deleted on disconnect**): the Stripe customer and subscription ids, the subscription's status, price lookup key (size and interval) now and for the current period, period end, whether it is set to end, and when it was last fetched from Stripe (`V21__billing.sql`, `V33__billing_period_price.sql`) | Billing (spec 2026-10-10): who is paid, and ending a subscription when its domain disconnects. Stripe, as merchant of record, holds the payer's email and card; we never receive them |
| `stripe_event` | None. Stripe event id, type and when it arrived | Webhook idempotency |
| `sku_price` | None. Public list prices only. | Estimated pricing |
| `scan_brief` | None. Aggregate facts and wording for the dashboard brief; deleted with its scan | The weekly summary (`docs/superpowers/specs/2026-09-27-ai-insights-phase1-design.md`). AI is off at launch (`AI_ENABLED=false`), so live briefs are the template wording |
| `brief_ai_attempt` | Tenant id and timestamp only; kept 2 days | The per-tenant daily cap on AI generations |
| `agent_finding` (V24) | Per situation the agent noticed after a scan: the kind (dormant seat, outside forwarding, no 2SV, new user, …), **the seat it is about** (a `seat` id, or the whole domain), its monthly figure with currency and provenance where it has one, and kind-specific facts (`details`: days inactive and the deciding signal, the outside **domain** of a forward, the admin role count, the licences and their prices, the storage a suspended and still licensed account holds when known (`usedMb`), the date after which a departed account went (`goneAfter`), and the day a super admin last signed in, when a review of it is raised (`lastSignInOn`), an add-on on an idle, suspended or archived seat (its product, the account's state), and whether nobody ever signed in to a dormant account (`neverSignedIn`, `firstPasswordNeverSet`), and the date Google's admin log shows an admin role was granted (`grantedOn`) or an account deleted (`deletedOn`); since V52, for the three groups kinds, the **group addresses** they name (up to 200, ten in the text), counts, and the top five outside **domains**). No email or name is stored in it; the seat id links to `seat`. Also the admin's state for it (open, snoozed until a date, ignored with **the reason the admin typed**) | What the agent knows (agent spec §2.1). Resolved by code when a later scan no longer shows it. **Empty while `AGENT_ENABLED=false`** |
| `agent_proposal` (V24) | Per proposed action: the kind (release a licence, suspend a user, review in the Admin console), **the seat** (id) and SKU, the finding ids, the figure, the template sentence (no name), its state, and the decision: when, **by which admin (their email)**, through which channel, and **the decline reason the admin typed** | What the agent proposes; **the admin decides each one**. Since step 2 (off until `AGENT_ACTIONS_ENABLED=true`), approving runs the action; `hold_reason` (V29) says why an approved proposal has not run yet (scope not granted, 50 actions a day reached, scan older than 8 days, outcome unknown; since V47 also the paid plan ended, the plan or renewal date changed after scheduling, or the scheduled date was missed), and `undo_of_action_id` (V29) links an undo proposal to the action it reverses. An approval may carry a date (V47): the date an approved action is scheduled for, the zone and time it is due, the latest time it may run, the plan type and renewal date it was scheduled under, and when the date was set; and when the admin chose Run now instead of the date (ruling 657). No second email: the admin who sets or changes the date is the one in `decided_by` |
| `data_transfer` (V54) | One row per data transfer the admin approved (data transfer spec 2026-11-21 §5.1): **the leaver's and the recipient's seat ids**, whether the calendar goes too, Radar's status, the action that asked Google (statuses as the spec lists them, `UNRESOLVED` after 14 days with no word from Google), **Google's transfer id**, Google's overall, Drive and Calendar status codes, **Google's last status answer verbatim** (a `transfers.get`, the request's own answer, or, when the status was read through the leaver's list, that `transfers.list` page: the users by Google id, application ids, statuses, request times), and when it was requested, last read, next due to be read and finished. No file, folder, event or calendar name | The leaver checklist's and Activity's "where it stands", traceable to Google's own answer (Rule 9). Deleted with its proposal, either seat and the tenant. **Empty while `DATA_TRANSFER_ENABLED=false`** |
| `action_evidence` (V29) | One row per attempt to act on an approval: **the seat** (id), SKU and product id, the kind of action, and the Google calls **verbatim**: before a licence write a `GET` of the user by Google id (V31), the precondition read (a `GET` of the licence assignment or the user) and the write, each with endpoint, verb, request, Google's status and Google's **response body, which names the user by email address** (the user resource masked to id, primary email, suspended and the two admin flags; the licence assignment with `userId`; the `PUT`'s answer masked to id, primary email and suspended). Also the outcome (running, done, failed, unknown, skipped because the seat changed) and its reason, **who approved it (their email)** and when, the action it undoes, if any, and when a scan closed a suspension's undo (V32), and, for a scheduled approval, the date it was scheduled for, the zone and time it was due, and when the date was set, or when the admin ran it now instead (V47), and, for a data transfer, the calls beyond those three (`more_calls`, V54: the recipient's Directory read masked to id, primary email, suspended and archived, which **names the recipient by email address**, the applications list, and any later transfer-list read that settled an unconfirmed request), each verbatim | Rule 8: every change is traceable to the approval and to Google's response; the Activity screen's Actions tab shows the calls; the undo needs the product id. **Empty while `AGENT_ACTIONS_ENABLED=false`** |
| `agent_preference` (V24) | Rules the admin gave the agent: ignore a seat (its id), an org unit (**its path**) or a finding kind, with **the reason typed** and **who added it (their email)** | So the agent stops raising what the admin said to leave alone. Each row is visible and deletable in Settings |
| `agent_routine` (V24) | Per routine (weekly briefing, changes, renewal countdown, monthly statement, and since V50 same-day security alerts): on or off, **the recipient's email** (the signed-in admin's, when they switch it on), **who switched it on (their email)** and when, the last period sent | Where and when the agent's emails go. Off until an admin switches a routine on. The email's unsubscribe link switches every routine for that address off |
| `agent_message` (V24) | One per email: **the recipient's email**, the subject, the frozen facts (counts, figures, dates, kinds; **never an email, name, Google id or org unit**, `BriefingPrivacyTest`), the rendered text and HTML, which proposals it carried (a same-day alert, V50: its counts by kind and Google's event keys, never an address or name), whether it was the sample, our `Message-ID`, and delivery state (attempts, sent time, SES's message id, the last error as an SES error code and HTTP status or an exception type only). **The rendered body names seats (their email addresses) only when the tenant switched names in email on**; with it off (the default) and in the sample briefing, it never does. `names_seats` (V35) records which; a queued message loses the names, by being rendered again from its facts, if the setting is switched off before it goes | The agent's emails and whether they were delivered; the Activity screen shows each one. Replaces `digest_outbox` (dropped in V25) |
| `agent_briefing` (V24) | None. Per scan: the briefing's wording (headline and lead sentences), a hash of the facts it was written from, who wrote it (template or AI) and the model and prompt version | So Home and the email show the same words without calling the model again |
| `spring_session`, `spring_session_attributes` (V26) | The server-side session (below): a random session id, its creation, last-access and expiry times, and the attributes, serialised, which include **the signed-in admin's email** | Keeping an admin signed in across requests and deploys |

The server-side session holds these values (`auth/OAuthController.kt`): a random OAuth `state`
and a PKCE code verifier, held only between the redirect to Google and the callback, which removes
both, to reject forged callbacks and stolen authorization codes; for a signed-out Connect click,
also a funnel marker holding only a traffic-source bucket (`FunnelMark`, §4), removed at the same
time; such a not-yet-signed-in session expires after 10 minutes idle
(`PRE_AUTH_SESSION_TIMEOUT_SECONDS`); and afterwards the tenant id,
**the signed-in admin's email**, which a price override and the agent's switches, rules and
decisions are attributed to, and the sign-in time. The session id is changed at sign-in
(`changeSessionId`), so a cookie planted before consent is worthless afterwards. Since agent step 1 (2026-10-28,
V26) sessions live **in Postgres** (Spring Session JDBC, the `spring_session` tables in §2), on
the encrypted disk with everything else, so a deploy or restart signs nobody out. Before that they
were in the container's memory, written to `data/sessions` across a graceful stop; that file is no
longer used. A session ends 12 hours after sign-in however active it is (`api/SessionSupport.kt`);
its idle timeout is also 12 hours (`server.servlet.session.timeout: 12h`, which the OAuth callback
applies at sign-in; since 2026-10-28, before that Spring Boot's default 30 minutes), so in practice
it ends by age. No API request creates one. Spring Session deletes
expired session rows itself (a cleanup job every minute by default). `POST /api/v1/session/logout` discards the server-side
session and nothing else. Its cookie is `__Host-SESSION`, `HttpOnly`, `Secure` and
`SameSite=Lax` (`application.yml`; Lax because Strict would drop the cookie on the redirect back
from Google and refuse every sign-in). It holds only a random session id, and it has no
`Max-Age`, so the browser drops it when it closes; after logout or expiry it still sits in the
browser until then but points at nothing. It is strictly necessary. The app sets **one other
cookie**, `wr_app` (`config/SecurityHeadersFilter.kt`): a readable marker holding only `1`, no
identifier, set when a signed-in browser opens `/` or an app screen and removed when a signed-out one does, with no
`Max-Age`, so that the inline script in `frontend/index.html` can hide the landing copy before first
paint. The only other browser state: the visitor's consent choice in `localStorage`
(`wr-analytics-consent`), and Google Analytics' `_ga`/`_ga_*` cookies, set by Google's script on
the start page only after Accept (§4).
API responses carry `Cache-Control: no-store`, so no seat list, CSV or PDF is kept in a browser
cache.

A connect we refuse (a partial grant, a personal account, not a super administrator) revokes
the grant Google just issued, and a grant replaced by another admin's is revoked too, so no
authorisation stays behind at Google that we no longer hold.

### 2.1 Where it runs (`infra/lightsail/`, live since 2026-10-05)

Everything is in AWS `eu-west-1` (Ireland), on **one Amazon Lightsail instance**
(`infra/lightsail/README.md`). It replaced the ECS + RDS + load balancer stack on 2026-10-05; that
stack and its database were deleted the same day, final snapshot included.

| Place | What customer data it holds | Protection and lifetime |
|---|---|---|
| Postgres 16 container, data on the attached disk `workspaceradar-data` (`/opt/workspaceradar/data/postgres`) | Everything in §2 | **Encrypted at rest:** Lightsail encrypts attached disks and their snapshots, with keys it manages. The instance's system disk isn't guaranteed to be encrypted, so no customer data or secrets are kept on it. Not reachable from outside: the port isn't published, only the app container connects |
| Daily automatic snapshots (instance and disk) | Everything in §2, as of that day | **7 days:** Lightsail keeps the last 7 daily snapshots and deletes older ones itself. Disk snapshots are encrypted |
| App container memory | A scan's data while it runs | Gone on restart or redeploy |
| System journal (container logs) | See below | **30 days** (`MaxRetentionSec=30day`) |
| `/opt/workspaceradar/.env` on the encrypted disk, `chmod 600` | None, apart from the Google customer ids of any complimentary or preview domains. The database credentials; `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `LR_TOKEN_KEY` (the key that encrypts refresh tokens), with `LR_TOKEN_KEY_ID` and `LR_RETIRED_TOKEN_KEYS` after a rotation; `GA4_MEASUREMENT_ID` and `GA4_API_SECRET` (`sync-analytics.sh`); `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET`, `BILLING_COMP_CUSTOMER_IDS`, `BILLING_PREVIEW_CUSTOMER_IDS` (`sync-billing.sh`); `AGENT_LINK_KEY` and the access key `AWS_ACCESS_KEY_ID` / `AWS_SECRET_ACCESS_KEY` of the IAM user `workspaceradar-agent` (`turn-on-agent.sh`); and plain settings such as `APP_IMAGE`, the domain names and the `AGENT_*`, `BILLING_*` and `CONTACT_*` switches. A copy of the secrets, all but the database credentials and any retired keys, stays in Secrets Manager (`licence-reclamation/app`) | Readable by the instance's admin user only |
| Caddy (TLS) | Passes traffic through; TLS ends here, HTTP redirects to HTTPS | **No access log** (Caddy writes none unless configured). Its error log has IP addresses and request headers filtered out (`Caddyfile`) |
| Docker and containerd data, and the swap file, all on the encrypted disk (`/opt/workspaceradar/{docker,containerd,swapfile}`) | Container configs and specs hold the resolved secrets (`.env` values). Swap can hold any paged-out memory, customer data included | Moved off the system disk on 2026-10-05. A grep of the system disk for `LR_TOKEN_KEY` found nothing. Docker and containerd refuse to start without the disk |

**What the application logs contain** (every `log.*` call in `backend/src/main/kotlin`, checked
2026-09-30): internal tenant ids and scan ids (random UUIDs), counts, Google's HTTP status and
error reason, the missing scope names or OAuth error code on a refused connect, and exception
class names. A failed scan is logged with the exception type and its first stack frame only, no
message (`ScanOrchestrator`). Other failures can still log an exception message and stack trace.
The production database URL sets `logServerErrorDetail=false`, so a Postgres error message does
not carry the row values that caused it. **No call logs an email address, a domain name, a person's name or
any seat data**, and the HTTP client that carries the OAuth secret and refresh token is pinned
below the level that logs bodies (`application.yml`). A failed agent email is logged, and
stored in `agent_message.last_error`, as the SES error code and HTTP status only, or the
exception's type and where it was thrown; never SES's message or a stack trace, either of which
can name the recipient (closed 2026-10-01, gap 6). The tenant id links a log line to a tenant row
while that row exists; after disconnect it links to nothing.

Lightsail alarms (instance status, CPU credits) and a Route 53 health-check alarm email the
operator's own address. They carry metric values only. The health check requests only
`/actuator/health/liveness`, which returns `{"status":"UP"}` and no data
(`infra/lightsail/README.md`, "Common tasks").

---

## 3. How long we keep it

| Data | Kept for | Where that is enforced |
|---|---|---|
| `scan_evidence` (raw responses) | **30 days**, or until disconnect, whichever is sooner | `scan/RetentionScheduler.kt`, `RETENTION = 30 days` |
| A scan and everything it stored (`seat_licence`, `seat_activity`, `dormancy_verdict`, `savings_line`, `ai_*`, `*hygiene*`, `seat_leaver_storage`, `addon_scan`, `addon_licence`, `admin_log_scan`, `forwarding_scan`, `mail_forwarding`, `edition_scan`, `security_read_scan`, `org_unit_seen`, `setting_verdict`, `role_assignment_seen`, and since V44 `admin_account_scan`, `admin_account_fact`, `mail_dns_scan`, `customer_report_scan`, `authorized_app`, and since V48 `drive_sharing_scan`, and since V49 `token_log_scan`, and since V51 `alert_center_scan`, `alert_center_alert`, and since V52 `groups_audit_scan`, `groups_audit_group`, and since V53 `mobile_device_scan`, `mobile_device_seen`) | **12 months.** Each tenant's two latest COMPLETE scans, its newest scan and any scan in flight are kept however old | `RetentionScheduler.pruneExpiredHistory`, `ScanJobRepository.pruneHistory`, `HISTORY_RETENTION = 365 days` |
| `admin_log_event` | **180 days; setting changes 35 days**, or until disconnect. Google's account warnings (`GOOGLE_FLAGGED`, since V44) 180 days, what Google itself keeps | `RetentionScheduler.pruneAdminLog`, `AdminLogRepository.pruneOutsideWindows` |
| `token_log_app` | **180 days after its scan's window ended** (never longer than Google keeps the token log), sooner with its scan or on disconnect | `RetentionScheduler.pruneTokenLog`, `TokenLogRepository.pruneApps` |
| `drive_sharing_owner` | **180 days after its scan's window ended** (never longer than Google keeps the Drive log), sooner with its scan or on disconnect. `drive_sharing_scan.boundary_keys` is emptied after **30 days**; the row itself follows its scan | `RetentionScheduler.pruneDriveSharing`, `DriveSharingRepository.pruneOwners` and `clearBoundaries` |
| `seat` (a person's email, org unit, last sign-in) | Until no kept scan refers to them, no kept admin-log event names them, **and** no scan has seen them for 12 months | `SeatRepository.pruneUnreferenced` |
| Everything else in §2 (except `billing_account` and `stripe_event`, below) | **Until the admin disconnects, or 12 months after an admin last opened the app**, unless a paid subscription is running; up to 60 days later if the warning could not be sent in time (below) | `auth/DisconnectService.kt`; `RetentionScheduler.disconnectAbandonedTenants`, `ABANDONED_AFTER = 365 days`, `ABANDON_NOTICE = 30 days` |
| `billing_account` | Kept through a disconnect on purpose, so a running subscription is ended and never charged again; **deleted 30 days after the subscription has ended** if the domain is not connected (owner decision 2026-10-10) | `BillingService.tenantDisconnected`; `RetentionScheduler.cancelOrphanedSubscriptions`; `RetentionScheduler.pruneEndedBillingAccounts` |
| `stripe_event` | **30 days** | `RetentionScheduler.pruneStripeEvents`, `STRIPE_EVENT_RETENTION = 30 days` |
| `scan_brief` | Deleted with its scan (12 months, or sooner on disconnect) | `V12__scan_brief.sql` foreign key `on delete cascade` to `scan_job` |
| `brief_ai_attempt` | **2 days** | `RetentionScheduler.kt`, `briefs.pruneAttempts(now - 2 days)` |
| `agent_finding` | While open; **365 days after it resolved**; or until disconnect | `RetentionScheduler.pruneResolvedFindings`, `AGENT_RECORD_RETENTION = 365 days` |
| `agent_proposal` | While open; **365 days after it was decided** (or expired); or until disconnect | `RetentionScheduler.pruneDecidedProposals` |
| `data_transfer` (V54) | **With its proposal**: a proposal is pruned only once its action rows are (365 days after the action finished), so a transfer's row lives as long as its evidence; deleted with either seat and on disconnect. `rollback_data_transfer_evidence` exists only after the rollback SQL ran (spec 2026-11-21 data transfer §5.3) and goes with its tenant | `ProposalRepository.pruneDecidedBefore` (cascade); tenant and seat cascade |
| `action_evidence` | **365 days after the action finished**; or until disconnect. A row still running is never pruned | `RetentionScheduler.pruneOldActions`, `ActionRepository.pruneFinishedBefore`, `AGENT_RECORD_RETENTION = 365 days`; tenant cascade |
| `agent_preference` | Until the admin deletes it in Settings, or disconnect | `DELETE /api/v1/agent/preferences/{id}`; tenant cascade |
| `agent_routine` (with the recipient's email) | Until disconnect. Switching a routine off or unsubscribing keeps the row, off. When another admin connects the domain, every routine addressed to someone else is switched off | Tenant cascade; `TenantProvisioner` |
| `agent_message` | **The rendered body (text and HTML) 30 days**, then blanked; **the row (recipient, subject, facts, delivery state) 365 days**, for the Activity screen; or until disconnect | `RetentionScheduler.pruneAgentMessageBodies` (`AGENT_MESSAGE_BODY_RETENTION = 30 days`), `pruneAgentMessages` (365 days) |
| `agent_briefing` | Deleted with its scan | `V24__agent_core.sql` foreign key `on delete cascade` to `scan_job` |
| `tenant_sku_price_override` in a currency the tenant no longer uses | Deleted when the admin changes the billing currency | `SavingsRecomputeService.changeCurrency` |
| **Database backups** (any of the above) | **Up to 7 days after it was deleted from the live database** | Lightsail automatic daily snapshots of the instance and the encrypted disk; Lightsail keeps the last 7 |
| Application logs | **30 days** | systemd journal, `MaxRetentionSec=30day` (`infra/lightsail/user-data.sh`) |
| Sessions (`spring_session*`) | **12 hours at most**, idle or not (10 minutes idle before sign-in completes); a restart no longer ends them. Expired rows are deleted by Spring Session's cleanup | `SessionSupport.kt`; `server.servlet.session.timeout` in `application.yml`; `OAuthController.PRE_AUTH_SESSION_TIMEOUT_SECONDS`; `V26__spring_session.sql` |

**Disconnect** (Settings → *Disconnect this domain…*, `DELETE /api/v1/tenant`, added 2026-09-24)
first revokes our Google grant, then deletes the `tenant` row. Every tenant-scoped table cascades
from it. `DisconnectTest` doesn't rely on the cascade declarations: it asks the database for
every table with a `tenant_id` column and checks each one is empty afterwards. A table added
later without a cascade fails that test.

**Deletion does not reach backups.** A disconnect, an expiry or a pruning deletes rows from the
live database only. The same rows stay in the daily snapshots for **up to 7 days**, and
nothing removes one tenant from a backup. They are overwritten as the backups age out. A restore
from a backup would bring deleted tenants back, so a restore would have to re-run the
deletions. Any erasure promise has to say "within 7 days from backups", not "at once
everywhere". A copy made when moving or shutting down the hosting (a final snapshot, an export such as
`move.dump`) has no automatic expiry. The legal pages promise it is deleted within 7 days,
which holds only if the operator follows the runbook (`infra/lightsail/README.md`). On
2026-10-05 the ECS stack's final RDS snapshot was deleted the same day.

A failed revoke doesn't stop the deletion. The admin is told to remove the app's access in their
Admin console themselves, because Google didn't confirm it.

**Automatic deletion of abandoned domains (since 2026-09-27).** `tenant.last_admin_seen_at` is set
on every `GET /api/v1/session`, which every app load and sign-in makes. After 90 days without
one, weekly monitoring pauses (`MonitoringScheduler`, `monitoring.idle-pause`) and resumes on
the next visit. After 12 months the domain is disconnected through the same `DisconnectService`
the admin's own button uses.

**The warning and the exception (since 2026-11-02).** 30 days before that, `scan/AbandonWarning.kt`
sends one email through SES to the connecting admin, at `oauth_credential.admin_email`, naming the
domain and the date, and records `tenant.abandon_warned_at` once SES accepted it. A deletion needs
both the 12 months and 30 days since the warning. Opening the app clears the warning. A failed send
is retried at each daily sweep; with no warning sent (SES failing, no mail sender, no credential),
the deletion goes ahead 13 months after the last visit, so retention does not depend on SES. A warning
that gets out only just before then still gives its 30 days, so the latest is 14 months (about 60 days late). A domain
with a paid subscription (`billing_account.status` in `EntitlementRules.PAID_STATUSES`, or `canceled`
with its paid period still running) is neither warned nor deleted, because `last_admin_seen_at` moves
only when someone opens the app, and an admin who pays and reads the emails need never do that;
paying also clears an earlier warning, so a payer who stops later is warned afresh. The 90-day pause
of weekly monitoring has no such exception.

---

## 4. Who it goes to

- **Amazon Web Services, `eu-west-1`: hosting.** The database, the app container, logs and
  secrets (§2.1). This is the one sub-processor that holds everything.
- **Google.** Only sign-in, the read calls in §1 and, on an admin's approval of that specific change,
  the four writes in §1 (release, re-assign, set suspended, and a data transfer, with data transfers on), made with the tenant's own OAuth token, and revoking that token on
  disconnect. Google is the data source. What a write sends Google is limited to the change itself
  (the user or licence named in the request). Separately, Google Analytics receives the
  anonymous funnel events and, with consent, the start-page measurement below.
- **Stripe (Managed Payments, merchant of record): billing.** When an admin upgrades, the app sends
  Stripe the Google customer id (`client_reference_id` and metadata) and the primary domain (as the
  customer's name), and creates the Checkout Session, portal sessions and subscription changes (on a disconnect, set to end
  with the period, or cancelled at once if a payment is overdue)
  (`billing/StripeSdkGateway.kt`, the only class that calls Stripe). Stripe collects the payer's
  card and email itself. Stripe receives no Workspace data, so it is not a sub-processor under the
  DPA; the privacy policy names it as a recipient. The GA4 funnel gains `checkout_started`,
  `subscription_started` and `subscription_ended`, carrying tier and interval only.
- **Contact form (`/contact`, `ContactController`): built, not live.** It is off unless
  `CONTACT_ENABLED=true` (`application.yml`; the deploy defaults it to false), and it needs SES
  (below), which is ready since 2026-10-31; the form itself has not been switched on. While off, the page renders but a message is refused as unavailable. When on:
  name, email address and message are **not stored**. They are forwarded at once via Amazon SES
  (eu-west-1) to the operator's mailbox (`contact.forward-to`, a deploy setting), with Reply-To
  set to the visitor. The visitor's IP address is held in memory by `ContactRateLimiter` for at
  most one hour and is never written to the database or the logs. Nothing about the message is
  logged; a failure is logged by type only. Spring's request loggers are pinned at INFO in
  `application.yml`, so even a raised log level can't print form fields (`ContactFormTest` checks
  at TRACE). The mailbox is `contact@workspaceradar.com`, an alias in the operator's Google
  Workspace, under Google's Cloud Data Processing Addendum (`docs/legal/README.md`).
- **Amazon Bedrock, in `eu-west-1`** (AI insights Phase 1, and the agent's briefing wording). **Off at launch** (`AI_ENABLED=false`);
  the legal pages don't describe it, so turning it on means restoring their passages first
  (`docs/legal/README.md`). When on, it receives aggregate figures only: counts, sums, dates,
  plan type; never a name, email, Google id or org unit, which `BriefPromptPrivacyTest` enforces
  at build time (and `BriefingPrivacyTest` for the agent's briefing facts, which are the same
  kind: counts, figures, kinds, dates; seat addresses for names in email travel beside the facts
  and never reach the model). Bedrock doesn't store inputs or outputs by default, the account is set to
  retention mode `none`, and Anthropic, the model's maker, has no access. Verified 2026-09-27
  against:
  - AWS, [Claude Opus 5 model card](https://docs.aws.amazon.com/bedrock/latest/userguide/model-card-anthropic-claude-opus-5.html)
  - Anthropic, [Claude in Amazon Bedrock](https://platform.claude.com/docs/en/build-with-claude/claude-in-amazon-bedrock)
  - AWS, [Data protection](https://docs.aws.amazon.com/bedrock/latest/userguide/data-protection.html),
    [Data retention](https://docs.aws.amazon.com/bedrock/latest/userguide/data-retention.html) and
    [Abuse detection](https://docs.aws.amazon.com/bedrock/latest/userguide/abuse-detection.html)
    (the storage exceptions for abuse detection name Claude Fable 5 and 5.1, not Opus 5)
- **Amazon SES, in `eu-west-1`** (the agent's emails, only when `AGENT_ENABLED=true`; and the
  contact form above). For an agent email it receives the recipient's address and the email
  itself: counts, amounts, dates, the domain name and anonymous seat descriptions; **seat email
  addresses only if the tenant switched names in email on** (off by default, never in the sample
  briefing). Recipients: an admin who switched a routine on, and once per domain the connecting
  admin, who receives the one sample briefing after their first own scan without switching
  anything on (it carries an unsubscribe link; spec §3.6). Separately, whichever of the agent or the
  contact form is on, the one warning before the deletion for inactivity (§3) goes to the connecting
  admin: their address and the domain name, no seat data. **Used live since 2026-10-31** for the
  agent (on in production; the first email, the sample briefing, went to the owner's own domain);
  the contact form is still off. (The change digest, which also used SES, was deleted on
  2026-10-28.)
- **Bedrock is not reachable from the live instance:** a Lightsail instance has no IAM role, and
  the only AWS credentials on it (since 2026-10-31) are the access key of the IAM user
  `workspaceradar-agent`, limited to `ses:SendEmail` on the `workspaceradar.com` identity
  (`infra/lightsail/turn-on-agent.sh`). Bedrock would need its action added first
  (`infra/lightsail/README.md`).
- **Google Analytics 4: anonymous server-side funnel events** (since 2026-10-05,
  `analytics/`). Off unless `GA4_MEASUREMENT_ID` and `GA4_API_SECRET` are both set.
  The server posts to the Measurement Protocol's EU endpoint (`region1.google-analytics.com`,
  `Ga4FunnelAnalytics`) from one background thread with a bounded queue, so a failure never
  reaches a request or a scan. Each event is built from an allow-list (`Ga4Payload`): the event
  name, a traffic-source bucket, for a failure a short error code (letters and `_` only, else
  `other`), `engagement_time_msec=1`, `non_personalized_ads=true`, and a **fresh random
  `client_id` per event**, so no two events can be linked. No IP address, user agent, email,
  domain, tenant, scan or Google id is ever passed in (`Ga4PayloadTest`).
  - Events (`FunnelEvent`): `landing_view` (a signed-out browser navigation to `/`, not a
    crawler, not a refused-consent return; `LandingViewFilter`), `connect_click`, `consent_ok`,
    `consent_failed` (with the `connect_error` code), `first_scan_ok` and `first_scan_failed`
    (with the scan's error code). Only new connections count: a signed-in admin reconnecting,
    crawlers and scripts following the Connect link, and **scheduled rescans** (since
    `511274a`) send nothing.
  - The bucket (`TrafficSource`) is one of `google`, `bing`, `other_search`, `chatgpt`,
    `perplexity`, `claude`, `gemini`, `copilot`, `marketplace`, `direct`, `other`, matched
    exactly on the referrer host or `utm_source`. The referrer URL and the raw `utm_source` never
    leave the app.
  - For the click to be attributed, the Connect button adds `ref` (the origin of the page that
    led to the start page, never a path; empty for a direct visit) and `utm_source` to
    `/oauth2/authorize` when clicked (`frontend/src/lib/analytics.ts`, `connectSourceQuery`).
    The server reduces them to the bucket at once (`OAuthController.funnelSource`) and keeps only
    the bucket in the pre-sign-in session until the callback (§2). Caddy keeps no access log, so
    the query string is not written anywhere.
- **Google Analytics 4 in the browser, only with consent** (since 2026-10-05, `2af25be`,
  `511274a`). The signed-out start page (Connect) shows a consent banner
  (`frontend/src/screens/ConsentBanner.tsx`, `src/lib/analytics.ts`), only on workspaceradar.com
  in a production build. Only after **Accept** is `gtag.js` (measurement id G-XXXXXXXXXX)
  loaded, with ad storage, ad user data and ad personalisation denied, Google signals off, and
  cookie lifetime 90 days (`_ga`, `_ga_*`). Decline or withdrawal (Cookie settings) stops it and
  deletes those cookies; Accept after a Decline on the same page grants again. The choice is kept
  in `localStorage` (`wr-analytics-consent`). It never runs inside the signed-in app, and never
  loads into a page that held the app (Connect after sign-out offers no banner). The CSP admits
  Google's GA4 hosts **only in the signed-out start page's policy**; the signed-in app, the API
  and every other page keep `'self'` (`SecurityHeadersFilter`, `SecurityHeadersTest`). Because
  `/` carries either policy, it is served with `Cache-Control: no-cache` and `Vary: Cookie`, so
  a cached signed-out copy is never reused signed in (`55eb902`).
- **GitHub: source code and CI, plus one deploy key that can reach everything.**
  - `.github/workflows/ci.yml` builds and tests with fixtures and a throwaway Testcontainers
    Postgres. No customer data is involved.
  - **`deploy.yml` deploys to the live instance over SSH** with the deploy key
    `LIGHTSAIL_SSH_KEY`. That key is a secret of the GitHub `production` environment, which only
    `master` and `v*` tags can use. It logs in as `ubuntu`, who has sudo and Docker, so **whoever
    controls that key, or a workflow run on those refs, could read the database and `.env`**.
    The workflow itself only ships the image, copies the compose file and restarts. It doesn't
    read data or logs, and it doesn't call Google.
  - Its AWS role (OIDC, `bootstrap.yaml`) can only read and set the instance's firewall, to open
    SSH to the runner for the length of a deploy. It cannot read a secret.
  - GitHub is therefore a party with potential access to production. The DPA (Annex 2) and privacy
    §8 name the automated deployment job and its own key; Annex 3 says why GitHub is not a sub-processor.
- **Nobody else.** Checked, not assumed:
  - The frontend's runtime dependencies are React plus MUI and Emotion. None of them loads
    anything from a network: the icons are bundled SVG and the fonts are self-hosted. The only
    script loaded from elsewhere is `gtag.js` above, after consent.
  - On 2026-09-26 the built bundle was searched for hosts. It contained only `www.w3.org` (SVG
    namespaces), `react.dev` and `mui.com` (links inside error messages), and `schema.org` (the
    JSON-LD `@context`), none of them fetched; the GA hosts were added with the consent banner.
  - Every outbound host in the backend's source is a Google or AWS host. (`http://evil.example`
    appears in `api/Csv.kt`, but only in a comment illustrating a CSV-injection payload, not in a
    request.)
  - The only exports are the admin's own downloads: CSV (`api/ExportController.kt`), the renewal
    plan (`api/RenewalPlanController.kt`) and the savings report PDF (`api/ReportController.kt`).
- **Fonts: self-hosted since 2026-09-25.** IBM Plex is served from the product's own origin
  (`frontend/public/fonts/`, under the SIL Open Font License), so no visitor's browser contacts
  Google's font servers. `src/styles/fonts.test.ts` fails if any third-party font host is
  referenced again.

---

## 5. Gaps a privacy policy cannot paper over

1. **A Marketplace uninstall isn't wired to disconnect.** Deletion is by disconnect (§3), and
   abandoned domains expire on their own after 12 months. The product isn't
   Marketplace-installed yet, so there's no uninstall event to receive.
2. **Backups outlive deletion by up to 7 days** (§3). Not a bug, but the privacy policy and DPA
   must say it (they do), and there is no per-tenant purge from a backup.
3. **A final snapshot or export has no automatic expiry** (§3). The 7-day promise holds only if
   the operator follows the runbook.
4. **GitHub can reach production** through the deploy key (§4). The legal pages say only the
   operator has access, and name the automated deployment job's SSH access for the length of a
   deployment (since 2026-11-02); they don't name GitHub, which receives no customer data.
5. **Org unit paths and custom role names are text an administrator typed** (`org_unit_seen.path`,
   `role_assignment_seen.role_name`, V45). Neither is a field about a person, but an administrator can write anything there,
   including a name. Both are cut to their column's length and shown only to the domain's own administrators. The raw
   `scan_evidence` rows of the settings audit also hold Google's ids of the groups and other accounts that hold a role, and
   the group or licence a policy applies to, for 30 days (§3); the tables above keep neither.
