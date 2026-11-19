# Google Workspace data WorkspaceRadar does not yet use: an inventory (as of 19 Nov 2026)

Scope legend used throughout:
- **(A)** readable with scopes already held: `admin.directory.user.readonly`, `admin.reports.audit.readonly`, `admin.reports.usage.readonly`, `apps.licensing` (+ `admin.directory.user` write, unverified).
- **(B)** needs a new non-restricted scope (sensitive or non-sensitive; each new sensitive scope = a free Google review).
- **(C)** needs a restricted scope (CASA). Listed briefly only.

Research method: official Google pages fetched on 2026-11-19 (developers.google.com/workspace/admin, docs.cloud.google.com/identity, knowledge.workspace.google.com, support.google.com/cloud, workspaceupdates.googleblog.com). Reddit not used.

---

## 1. Reports API audit log (activities.list): every applicationName, and which events matter

### Takeaway
The single `admin.reports.audit.readonly` scope (already held and verified) reads the audit log for **every** application, including Drive, Gmail (since Aug 2025), Gemini (since Jul 2025), admin, login, groups, mobile, SAML, Meet, Chrome, rules and ~40 others. This is the biggest pool of untapped (A) data: admin-privilege changes, settings changes, suspicious logins, password leaks, external Drive sharing, out-of-domain forwarding, OAuth app grants, Gemini use per user.

### Cited Findings
**The endpoint and scope**
- `GET https://admin.googleapis.com/admin/reports/v1/activity/users/{userKey|all}/applications/{applicationName}`; required scope `https://www.googleapis.com/auth/admin.reports.audit.readonly` (one scope for all applications) — [activities.list](https://developers.google.com/workspace/admin/reports/reference/rest/v1/activities/list)
- Query parameters: `eventName`, `filters` (`param op value`, ops `== <> < <= > >=`), `startTime`/`endTime`, `actorIpAddress`, `orgUnitID`, `groupIdFilter` (groups must be on a filtering allowlist), `resourceDetailsFilter` (max 5 fields), `networkInfoFilter` (regionCode), `statusFilter`, `applicationInfoFilter` (oAuthClientId), `agentInfoFilter`, `deviceFilter` (deviceId, deviceType, deviceOsVersion), `maxResults` (default 1000). `includeSensitiveData` works only for Rules (DLP), Chat and Workspace Studio. If `startTime` is >180 days back the window defaults to last 180 days. **Gmail requests require startTime and endTime, max 30-day range** — [activities.list](https://developers.google.com/workspace/admin/reports/reference/rest/v1/activities/list)
- Full applicationName enum (Nov 2026): `access_transparency, admin, calendar, chat, drive, gcp, gmail, gplus, groups, groups_enterprise, jamboard, login, meet, mobile, rules, saml, token, user_accounts, context_aware_access, chrome, data_studio, keep, vault, gemini_in_workspace_apps, classroom, assignments, cloud_search, tasks, data_migration, meet_hardware, directory_sync, ldap, profile, access_evaluation, admin_data_action, contacts, takeout, graduation, voice, chrome_sync, workspace_studio, gemini_notebook` — [activities.list](https://developers.google.com/workspace/admin/reports/reference/rest/v1/activities/list)
- Edition notes stated in the enum: `drive` "only available to Google Workspace Business and Enterprise customers"; `keep` same — [activities.list](https://developers.google.com/workspace/admin/reports/reference/rest/v1/activities/list)

**Latency and retention (audit logs)**
- Admin log: near real time (couple of minutes), 6 months. Login events: near real time; user account events: tens of minutes; 6 months. Token: "a couple of hours", 6 months. Drive, Gmail, SAML, Meet, Chat, Rules, Gemini, Gemini Notebook: near real time, 6 months. Groups and Calendar: tens of minutes up to a couple of hours, 6 months — [Data retention and lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times)

**`login` (user log events) — (A)**
- Events: `2sv_enroll`, `2sv_disable`, `password_edit`, `recovery_email_edit`, `recovery_phone_edit`, `recovery_secret_qa_edit`, `account_disabled_password_leak` (param `affected_email_address`), `passkey_enrolled`, `passkey_removed`, `suspicious_login`, `suspicious_login_less_secure_app`, `suspicious_programmatic_login` (params `affected_email_address`, `login_timestamp`), `user_signed_out_due_to_suspicious_session_cookie`, `account_disabled_generic`, `account_disabled_spamming`, `account_disabled_spamming_through_relay`, `account_disabled_hijacked`, `titanium_enroll`/`titanium_unenroll` (Advanced Protection), `gov_attack_warning`, `blocked_sender`, `email_forwarding_out_of_domain` (param `email_forwarding_destination_address`), `login_success` (`is_suspicious`, `login_challenge_method`, `login_type`), `login_failure`, `login_challenge`, `login_verification` (`is_second_factor`), `logout`, `risky_sensitive_action_allowed` / `risky_sensitive_action_blocked` (`sensitive_action_name`). `login_type` ∈ google_password, saml, exchange, reauth, unknown; `login_challenge_method` includes password, security_key, google_prompt, passkey, recaptcha — [Login events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/login)
- Since 17 Mar 2025, login events cover more challenge types (Passkey, Device Prompt, SAML) — [Admin SDK release notes](https://developers.google.com/workspace/admin/release-notes)

**`user_accounts` — (A)**
- Events: `2sv_disable`, `2sv_enroll`, `password_edit`, `recovery_email_edit`, `recovery_phone_edit`, `recovery_secret_qa_edit`, `titanium_enroll`, `titanium_unenroll`, `email_forwarding_out_of_domain` — [User accounts events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/user-accounts)

**`admin` (Admin console audit) — (A)**
- User Settings events include `CREATE_USER`, `DELETE_USER`, `SUSPEND_USER`, `UNSUSPEND_USER`, `ARCHIVE_USER`/`UNARCHIVE_USER`, `UNDELETE_USER`, `GRANT_ADMIN_PRIVILEGE`, `REVOKE_ADMIN_PRIVILEGE`, `GRANT_DELEGATED_ADMIN_PRIVILEGES`, `CHANGE_PASSWORD`, `CHANGE_PASSWORD_ON_NEXT_LOGIN`, `TURN_OFF_2_STEP_VERIFICATION`, `USER_PUT_IN_TWO_STEP_VERIFICATION_GRACE_PERIOD`, `GENERATE_2SV_SCRATCH_CODES`, `ADD/REMOVE/CHANGE_RECOVERY_EMAIL|PHONE`, `MOVE_USER_TO_ORG_UNIT`, `RENAME_USER`, `MAIL_ROUTING_DESTINATION_ADDED/REMOVED`, **`CREATE_EMAIL_MONITOR`** (params incl. `EMAIL_MONITOR_DEST_EMAIL`, levels for incoming/outgoing/draft/chat), `DELETE_EMAIL_MONITOR`, **`REQUEST_MAILBOX_DUMP`**, `REQUEST_ACCOUNT_INFO`, `CREATE_DATA_TRANSFER_REQUEST` (`APPLICATION_NAME`, `DESTINATION_USER_EMAIL`), `REVOKE_ASP`, `REVOKE_3LO_TOKEN`, `REVOKE_3LO_DEVICE_TOKENS`, `VIEW_TEMP_PASSWORD`, `DOWNLOAD_USERLIST`, `RESET_SIGNIN_COOKIES`, `PASSKEY_REVOKED`, `REVOKE_SECURITY_KEY`, `UNENROLL_USER_FROM_STRONG_AUTH`, `UNENROLL_USER_FROM_TITANIUM`, `GMAIL_RESET_USER`, `USER_INVITE` — [Admin User Settings events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-user-settings)
- `CHANGE_APPLICATION_SETTING` (type APPLICATION_SETTINGS; message "For {APPLICATION_NAME}, {SETTING_NAME} changed from {OLD_VALUE} to {NEW_VALUE}"; params include `APPLICATION_EDITION`, `APPLICATION_NAME`) — [Admin Application Settings events](https://developers.google.com/admin-sdk/reports/v1/appendix/activity/admin-application-settings)
- `ASSIGN_ROLE` (type DELEGATED_ADMIN_SETTINGS; params `ROLE_NAME`, `ORG_UNIT_NAME`); sample `GET .../applications/admin?eventName=ASSIGN_ROLE` — [Admin Delegated Admin Settings events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-delegated-admin-settings)

**`token` — (A; partly used today)**
- Events: `activity` (api_name, app_name, client_id, client_type, method_name, num_response_bytes, product_bucket — an app actually pulling data), `authorize` (scope, scope_data), `deny` (rejection_type, e.g. admin block), `request` (requester_email, app_request_info — a user asking the admin to allow an app), `revoke` — [Token events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/token)

**`drive` — (A; Business and Enterprise, so Business Starter included)**
- Sharing events: `change_acl_editors` (old/new_value owner|writers, `old_visibility`, `visibility`, `visibility_change` ∈ external|internal|none), `change_document_access_scope` (old/new_value can_view|can_comment|can_edit|none|owner, `target_domain`, `visibility_change`), `change_document_visibility` — [Drive events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/drive)
- `visibility` values: `private`, `shared_internally`, `shared_externally` ("Shared with explicit users/groups external to the domain"), `people_with_link`, `public_on_the_web`; other params `target_user`, `owner_is_shared_drive`, `shared_drive_id`, `doc_type`, `primary_event`, `billable`, `is_encrypted`; events also include `download`, `copy` (`copy_type` internal|external), `delete` (`deletion_reason`), `request_access`, `email_as_attachment`, print/preview — [Drive events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/drive)
- Since 16 Sep 2025, Drive events also fire when applications prefetch Drive item content — [Admin SDK release notes](https://developers.google.com/workspace/admin/release-notes)

**`gmail` — (A, new Aug 2025)**
- Gmail activity events retrievable via `activities.list` with `applicationName=gmail` since 20 Aug 2025 — [Admin SDK release notes](https://developers.google.com/workspace/admin/release-notes)
- Single eventName `delivery`; action given by `event_info.mail_event_type` (0–35), e.g. 1 sent, 2 received, 3 user reported spam/phishing, 4 Gmail flagged spam post-delivery, 5 quarantined, 15 link clicked, 17 attachments downloaded, 18 saved to Drive, 30 bounced, 33 API access, 34 rejected/throttled — [Gmail events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/gmail)

**`gemini_in_workspace_apps` — (A, new Jul 2025)**
- Event `feature_utilization` (type `ai_usage_event`); params `action` (summarize, generate_text, proofread, …), `app_name` (gemini_app, gmail, docs, sheets, slides, meet, chat, drive, keep, vids, notebooklm, classroom), `event_category` (active_conversations, active_generate, active_summarize, active_unspecified, `inactive` = not counted as active use), `feature_source` (side_panel, help_me_write, take_notes_for_me, workflows_execution…). Logs start 2025-06-20; 180 days — [Gemini events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/gemini-in-workspace-apps); available via API since 1 Jul 2025 — [release notes](https://developers.google.com/workspace/admin/release-notes)

**Other**
- Chat supports usage reports and new `conversation_read` event (14 Feb 2025) — [release notes](https://developers.google.com/workspace/admin/release-notes)

### Inferences
- Radar likely only reads `login`, `token` and usage reports today; the `admin` application alone would power an "admin changes this week" briefing section (new super admin, 2SV turned off for a user, email monitor created, mailbox export requested, settings changed) with no new scope.
- `drive` sharing events with `visibility_change=external` or `visibility=public_on_the_web` give a per-user "files made public / shared outside" count without any Drive scope. This is metadata from the audit log, not content.
- `token` `request` events tell Radar which apps users are asking the admin to approve; `activity` events with `num_response_bytes` show which third-party apps actually pull data (stale vs active grants).
- `gemini_in_workspace_apps` `event_category != inactive` per user is a stronger "is this Gemini seat used" signal than usage-report counters, and should feed the Gemini add-on finding.
- `gmail` events add phishing/spam-report signals and link-click-on-phishing exposure but are per-message; the 30-day window and volume (every send/receive) make it expensive to poll — query with `filters` on `mail_event_type`.

### Gaps
- I did not fetch the Meet, Groups, Mobile, SAML, Chrome, context_aware_access, rules, vault, takeout, admin_data_action and workspace_studio event pages; event names for those are not verified here (index: https://developers.google.com/workspace/admin/reports/v1/appendix/activity/).
- `change_user_access` and `shared_drive_membership_change` were not found in the Drive page parts read (page is 342k chars); only the three ACL events above were confirmed.
- Edition gating of Gmail log events was not stated on the API page; the Admin console historically gates Gmail log search to Enterprise/Education. Treat as unverified.
- The fetch of the main "admin" appendix URL returned 404; the admin events are split across category pages (User Settings, Application Settings, Delegated Admin Settings, Security Settings, Domain Settings, Licenses, etc.). Licence-event names (e.g. licence assign/revoke) were not confirmed.

---

## 2. Reports API usage reports (customerUsageReports / userUsageReports / entityUsageReports)

### Takeaway
The already-held `admin.reports.usage.readonly` gives per-user and domain-wide counters Radar is not using: passkeys/security keys, number of admin roles, less-secure-apps allowed, locked/archived users, storage %, Gmail IMAP/POP/web last-use, Drive external/public file counts, active-user counts per app, Vault/legacy licence counts. Latency 1–5 days.

### Cited Findings
- Customer endpoint `GET https://admin.googleapis.com/admin/reports/v1/usage/dates/yyyy-mm-dd?parameters=app:param,...`; report window up to the last 450 days — [Customer usage guide](https://developers.google.com/workspace/admin/reports/v1/guides/manage-usage-customers)
- Customer report applications: accounts, calendar, chat, classroom, ChromeOS devices (`cros`), drive/docs, gmail, gplus, sites, meet, mobile — [Customer params index](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/customers). User report applications: accounts, chat, classroom, drive/docs, gmail, gplus — [User params index](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/users)
- **User `accounts:*` (28 params):** `disabled`, `disabled_reason`, `drive_used_quota_in_mb`, `gmail_used_quota_in_mb`, `gplus_photos_used_quota_in_mb`, `is_2sv_enforced`, `is_2sv_enrolled`, `is_2sv_protected`, `is_archived`, `is_less_secure_apps_access_allowed`, `is_suspended`, `num_authorized_apps`, `num_passkeys_enrolled`, `num_roles_assigned`, `num_security_keys`, `password_length_compliance`, `password_strength`, `timestamp_creation`, `timestamp_last_login`, `timestamp_last_sso`, `total_quota_in_mb`, `used_quota_in_mb`, `used_quota_in_percentage`, `user_has_overridden_name`, plus names. `is_super_admin`/`is_delegated_admin` support ended 15 Nov 2024 (use RoleAssignments) — [User accounts params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/users-accounts)
- **Customer `accounts:*` (51 params) incl.:** `authorized_apps` (list of third-party apps with users per app), `num_authorized_apps`, `num_users`, `num_suspended_users`, `num_archived_users`, `num_locked_users`, `num_disabled_accounts`, `num_1day/7day/30day_logins`, `num_users_2sv_*` (enforced/enrolled/not_enrolled_but_enforced/not_protected…), `num_passkeys_enrolled`, `num_users_with_passkeys_enrolled`, `num_security_keys`, `num_users_less_secure_apps_access_allowed/denied`, `num_users_password_strength_weak/strong/unknown`, `num_users_password_length_non_compliant`, `num_users_used_quota_ge_80percent`, `team_drive_used_quota_in_mb` (shared drive storage), `customer_used_quota_in_mb`, `total_quota_in_mb`, `vault_total_licenses`, legacy `gsuite_*_total/used_licenses` — [Customer accounts params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/customers-accounts)
- **User `gmail:*`:** `is_gmail_enabled`, `num_emails_sent/received/exchanged`, `num_spam_emails_received`, `timestamp_last_access` (includes non-user access such as mail delivery), `timestamp_last_interaction`, `timestamp_last_imap`, `timestamp_last_pop`, `timestamp_last_webmail` (all "in the last 30 days") — [User Gmail params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/users-gmail)
- **Customer `drive:*`:** `num_owned_items_with_visibility_shared_externally_added/removed/delta`, `..._public_...`, `..._anyone_with_link_...`, `..._anyone_in_domain_...`, `num_owned_external_items_added`, `num_sharers`, `num_items_created/edited/viewed/trashed`, per-type `num_google_<type>_<action>`, `num_1day/7day/30day_active_users`, `num_monthly_active_users`, `num_collaborators`, `num_consumers`, `num_creators`. Each file counted once at its most public visibility; shared-drive-owned files excluded from owner metrics — [Customer Drive params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/customers-drive)
- Lag: Accounts report 1–5 days; Gmail/Drive/Calendar/Chat/Mobile reports 1–3 days; adoption metrics 1–6 days. API retention: customer/user usage 15 months; entity usage 30 days — [Data retention and lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times)

### Inferences
- `accounts:num_roles_assigned` per user (A) is a cheap way to list every admin (not just super admins) without the rolemanagement scope; it does not say which role.
- `timestamp_last_imap/pop` + `is_less_secure_apps_access_allowed` flags legacy-protocol mail clients (a password-only path that bypasses 2SV prompts) per user.
- `num_passkeys_enrolled`/`num_security_keys` lets Radar grade 2SV strength (passkey/key vs SMS), especially for admins.
- `used_quota_in_percentage` and `num_users_used_quota_ge_80percent` support a "storage near full → upgrade pressure vs pooled storage" insight; `team_drive_used_quota_in_mb` shows shared-drive storage.
- Customer `accounts:authorized_apps` gives the domain-wide third-party-app list with user counts in one call, cheaper than walking token events.

### Gaps
- Meet, Calendar, Chat, Classroom, Sites, cros and mobile parameter pages were not fetched (links in the index pages above). No Gemini/AI parameter appears in the user usage report index; Gemini usage seems to be exposed only via the audit log (section 1).
- Entity usage reports: the only retention fact found is 30 days; which entities are supported (historically only Google+ communities) was not re-verified.

---

## 3. Directory API beyond users

### Takeaway
Groups, org units, roles, domains, devices, per-user OAuth tokens and app passwords all need **new** Directory scopes (B). None is restricted. The user resource itself (already readable) still has unused fields: recovery email/phone, `agreedToTerms`, `changePasswordAtNextLogin`, `isMailboxSetup`, `suspensionReason`, `archived`, `organizations.costCenter/department`, `relations` (manager), `isGuestUser`, `ipWhitelisted`.

### Cited Findings
**Directory scopes (complete list)** — [Directory authorizing guide](https://developers.google.com/workspace/admin/directory/v1/guides/authorizing); descriptions — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)
- `admin.directory.group.readonly` ("Retrieve groups, group aliases, and member information"); `admin.directory.group.member.readonly`
- `admin.directory.orgunit.readonly`
- `admin.directory.rolemanagement.readonly` ("Get and list roles, privileges, and role assignments")
- `admin.directory.domain.readonly`; `admin.directory.customer.readonly`
- `admin.directory.device.mobile.readonly`; `admin.directory.device.chromeos.readonly`
- `admin.directory.user.security` ("application-specific password, OAuth token, and verification code operations"; described as "Manage data access permissions for users on your domain" — there is **no read-only variant**)
- `admin.directory.user.alias.readonly`, `admin.directory.userschema.readonly`, `admin.directory.resource.calendar.readonly`

**User resource fields (already readable with `admin.directory.user.readonly`)** — [users resource](https://developers.google.com/workspace/admin/directory/reference/rest/v1/users)
- `suspended`, `suspensionReason` (only when suspended), `suspensionTime`, `archived`, `archivalTime`, `isAdmin`, `isDelegatedAdmin`, `agreedToTerms` (true after first login + ToS), `changePasswordAtNextLogin`, `ipWhitelisted` (deprecated IP allowlist), `isEnrolledIn2Sv`, `isEnforcedIn2Sv`, `recoveryEmail`, `recoveryPhone`, `creationTime`, `lastLoginTime`, `isMailboxSetup`, `emails`, `aliases`, `nonEditableAliases`, `organizations[].costCenter/department/title/location`, `relations[]` (manager, assistant), `includeInGlobalAddressList`, `customSchemas`, `posixAccounts`, `sshPublicKeys`, `isGuestUser`, `guestAccountInfo.primaryGuestEmail`, `thumbnailPhotoUrl`

**Tokens (needs `admin.directory.user.security`)**
- `tokens.list/get/delete` per user; fields `clientId`, `displayText`, `scopes[]`, `anonymous` (unregistered client), `nativeApp`, `userKey` — [tokens resource](https://developers.google.com/workspace/admin/directory/reference/rest/v1/tokens); scope — [authorizing guide](https://developers.google.com/workspace/admin/directory/v1/guides/authorizing)

**Role assignments (needs `admin.directory.rolemanagement.readonly`)**
- Fields `roleId`, `assignedTo` (user, group or service account), `assigneeType` USER|GROUP, `scopeType` CUSTOMER|ORG_UNIT, `orgUnitId`, `condition` (Groups Editor/Reader only; needs Enterprise Standard/Plus, Education Plus or Cloud Identity Premium), `expirationDetails.expireTime` (time-bound admin) — [roleAssignments](https://developers.google.com/workspace/admin/directory/reference/rest/v1/roleAssignments)

**Mobile devices (needs `admin.directory.device.mobile.readonly`)**
- `status`, `type`, `model`, `os`, `email`, `firstSync`, `lastSync`, `deviceCompromisedStatus`, `encryptionStatus`, `devicePasswordStatus`, `securityPatchLevel`, `privilege`, `unknownSourcesStatus`, `developerOptionsStatus`, `adbStatus`, `managedAccountIsOnOwnerProfile`, `supportsWorkProfile` — [mobiledevices](https://developers.google.com/workspace/admin/directory/reference/rest/v1/mobiledevices)

### Inferences
- With no new scope Radar can add: users with no recovery email/phone (account-recovery risk), users who never accepted ToS (`agreedToTerms=false` = provisioned but never used, a strong idle-seat signal complementary to Reports activity), `changePasswordAtNextLogin` stuck true for weeks (account never claimed), cost-center/department grouping of savings, manager-based routing ("ask Anna's manager before releasing").
- `rolemanagement.readonly` is the cleanest upgrade for "who is an admin and with which role", including group-assigned roles (a group member silently inheriting admin) and time-bound roles.
- `admin.directory.user.security` is a read/write scope; it would expose per-user token lists and ASPs, but Radar already gets app grants from token audit events and `num_authorized_apps`, so the extra scope buys little.
- `group.readonly` would allow "groups that accept external members/posts" only in combination with Groups Settings (section 4); on its own it gives membership and external members (by email domain).
- `domain.readonly` lists secondary domains and verification state; small value.

### Gaps
- `asps` and `verificationCodes` resources were not fetched (both under `admin.directory.user.security`).
- `chromeosdevices` fields (e.g. auto-update expiration, last sync) were not fetched.

---

## 4. Other APIs: Alert Center, Policy API, Groups Settings, Chrome, Data Transfer, Licence Manager, Reseller, Vault, Gmail settings, Meet, Events

### Takeaway
The highest-value new scopes are **`apps.alerts`** (Google's own detections: leaked password, suspicious login, government attack, phishing post-delivery, device compromised, ransomware, sensitive admin actions; all editions) and **`cloud-identity.policies.readonly`** (read the actual Admin console settings: 2SV enforcement, Gmail auto-forwarding/IMAP/POP, Drive external sharing defaults, third-party app access, Marketplace allowlist, Meet/Chat external; GA Feb 2025, all editions, **super admin only**). Neither is restricted. Gmail settings scopes are restricted (C).

### Cited Findings
**Alert Center API — (B) `https://www.googleapis.com/auth/apps.alerts`** ("See and delete your domain's Google Workspace alerts, and send alert feedback") — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)
- v1beta1, "available to all Google Workspace customers"; sample uses a service account delegated to an admin — [Alert Center guide](https://developers.google.com/workspace/admin/alertcenter/guides)
- 53 alert types incl.: Leaked password, Suspicious login, Suspicious login (less secure app), Suspicious programmatic login, User suspended (spam / relay / suspicious activity), Account suspension warning, Government attack warning, Malware reclassification, Phishing reclassification, Misconfigured whitelist, User reported phishing, Suspicious message reported, User reported spam spike, Device compromised, Suspicious device activity, APNS certificate expiring/expired, Activity Rule, DLP, Apps outage, Primary admin changed, SSO profile added/updated/deleted, Super admin password reset, Google Mandatory Service Announcements (Billing/Legal/Product/Security), Customer abuse detected, Calendar/Drive/Email/Mobile settings changed, New user added, Suspended user made active, User deleted, User granted Admin privilege, Admin privilege revoked, User's password changed, Customer takeout initiated (domain data export), Potential ransomware detected, File syncing resumed, Access Approvals request, Client-side encryption unavailable — [Alert types](https://developers.google.com/workspace/admin/alertcenter/reference/alert-types)
- Starting an investigation from an alert requires an Enterprise edition — [About the alert center](https://knowledge.workspace.google.com/admin/security/about-the-alert-center)

**Cloud Identity Policy API — (B) `https://www.googleapis.com/auth/cloud-identity.policies.readonly`** ("See policies in your Cloud Identity Organization.") — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)
- "Only a super administrator can use the Cloud Identity Policy API"; returns the "underlying source of truth policies where a value has been explicitly set" per OU/group — [Policy API overview](https://docs.cloud.google.com/identity/docs/concepts/overview-policies)
- GA 20 Feb 2025, "Available to all Google Workspace customers", added Calendar, Gmail and 2SV settings — [Workspace Updates, Policy API GA](https://workspaceupdates.googleblog.com/2025/02/policy-api-general-availability.html)
- Mutate endpoints for DLP rules added 8 Jun 2026 (API-only, super admin) — [Workspace Updates, DLP mutate](https://workspaceupdates.googleblog.com/2026/06/introducing-workspace-policy-api-mutate-endpoints-for-DLP.html)
- Readable settings include: `api_controls.unconfigured_third_party_apps` (access_level), `api_controls.internal_apps`, `api_controls.app_approval_requests`, `api_controls.google_services`; `calendar.primary_calendar_max_allowed_external_sharing`, `calendar.external_invitations`; `chat.external_chat_restriction`, `chat.chat_file_sharing`, `chat.chat_apps_access`; `drive_and_docs.external_sharing` (external_sharing_mode…), `drive_and_docs.general_access_default`, `drive_and_docs.shared_drive_creation`, `drive_and_docs.drive_for_desktop`, `drive_and_docs.drive_sdk`; `gemini_app.unlicensed_user_access`, `gemini_app.conversation_history`, `gemini_for_workspace.beta_features`; `gmail.auto_forwarding`, `gmail.imap_access`, `gmail.pop_access`, `gmail.mail_delegation`, `gmail.per_user_outbound_gateway`, `gmail.spoofing_and_authentication`, `gmail.email_attachment_safety`, `gmail.links_and_external_images`, `gmail.enhanced_pre_delivery_message_scanning`, `gmail.external_recipient_warning`, `gmail.email_spam_filter_ip_allowlist`, `gmail.comprehensive_mail_storage`; `groups_for_business.groups_sharing` (ownersCanAllowExternalMembers…); `workspace_marketplace.apps_allowlist`, `apps_access_options`; `meet.safety_domain`, `meet.safety_access`, `meet.video_recording`, `meet.automatic_recording`; `devices.*` (encryption, compromised_devices, activation_approval, Android/iOS controls); `data_regions.*`; `directory.external_directory_sharing`; `provisioning.conflicting_accounts_management`; `rule.dlp` — [Supported settings](https://docs.cloud.google.com/identity/docs/concepts/supported-policy-api-settings)
- Allowlisted Domains API (Cloud Identity, trusted external sharing partners) GA 20 Aug 2026, all customers; privilege "domain management or domain allowlist management"; scope not stated — [Workspace Updates](https://workspaceupdates.googleblog.com/2026/08/allowlisted-domains-api-now-generally-available.html)

**Groups Settings API — (B) `https://www.googleapis.com/auth/apps.groups.settings`** ("View and manage the settings of a G Suite group"; read/write only) — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)
- Fields: `whoCanJoin` (up to anyone on the internet), `whoCanViewMembership`, `whoCanViewGroup`, `whoCanPostMessage`, `allowExternalMembers`, `whoCanAddExternalMembers`, `whoCanDiscoverGroup`, `archiveOnly`, `isArchived`, `membersCanPostAsTheGroup`, `messageModerationLevel`, `includeInGlobalAddressList` — [Groups Settings resource](https://developers.google.com/workspace/admin/groups-settings/v1/reference/groups)

**Cloud Identity (other) — (B)**: `cloud-identity.groups.readonly`, `cloud-identity.devices.lookup`, `cloud-identity.inboundsso` — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)

**Chrome Management / Policy — (B)**: `chrome.management.reports.readonly`, `chrome.management.appdetails.readonly`, `chrome.management.telemetry.readonly`, `chrome.management.profiles.readonly`, `chrome.management.policy.readonly` — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes). `reports:countChromeVersions` and `reports:countInstalledApps` under `customers/*`, needing the Chrome Management admin privileges "View Chrome Versions Report" / "View Extensions List Report" — [Chrome Management reports guide](https://developers.google.com/chrome/management/guides/reports_api)

**Data Transfer API — (B)** `admin.datatransfer.readonly` ("View data transfers between users in your organization") — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes). (Creation of transfers is also visible in the admin audit log as `CREATE_DATA_TRANSFER_REQUEST`, (A) — [Admin User Settings events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-user-settings).)

**Enterprise License Manager — (A, `apps.licensing`)** product/SKU IDs Radar can price or flag — [Products and SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products)
- Google-Apps: Business Starter 1010020027, Standard 1010020028, Plus 1010020025, Enterprise Starter 1010020029, Enterprise Standard 1010020026, Enterprise Plus 1010020020, Enterprise Essentials 1010060003, Essentials Plus 1010060005, Essentials 1010060001, Frontline Starter 1010020030, Standard 1010020031, Plus 1010020034, Business Continuity 1010020035 / Plus 1010020036.
- Archived User (product 101034): Business Starter/Standard/Plus Archived 1010340005/6/3, Enterprise Standard/Plus Archived 1010340004/1 (with "unarchive to" SKU).
- Gemini: product 101068 SKU 1010680001 "Gemini Enterprise Business Edition"; product 101047: Gemini Labs 1010470002, Gemini Security 1010470006, Gemini Meet 1010470007, AI Expanded Access 1010470009; Education AI SKUs.
- Others with seats: Google Voice 101033 (Starter/Standard/Premier/SIP Link), Google Vault (incl. `Google-Vault-Former-Employee`), AppSheet 101038/101054, Cloud Identity Premium 101005, Chrome Enterprise Premium 101040, Additional Storage 101043 (100 GB/1 TB/10 TB), Meet Global Dialing 101036, Assured Controls 101039, Chat Interoperability 101052, Colab Pro 101050. Chromebook device licences are not supported by the API.
- Rename 30 Dec 2025: "Gemini Education" → "Google AI Pro for Education" — [release notes](https://developers.google.com/workspace/admin/release-notes)

**Reseller API — not usable**: scopes `apps.order`, `apps.order.readonly` — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes); products are distributed "through distribution channels such as authorized Google Workspace resellers", plans `ANNUAL_MONTHLY_PAY`, `ANNUAL_YEARLY_PAY`, `FLEXIBLE`, `TRIAL`, `FREE` — [Reseller API overview](https://developers.google.com/workspace/admin/reseller/v1/how-tos/concepts)

**Vault API — (B)** `ediscovery.readonly` ("View your eDiscovery data") — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)

**BigQuery export — not an API scope, edition-gated**: Frontline Standard/Plus, Enterprise Standard/Plus, Education Standard/Plus, Enterprise Essentials Plus only; 180 days activity, 450 days usage; activity export has BigQuery ingestion cost — [BigQuery export](https://knowledge.workspace.google.com/admin/reports/set-up-service-log-exports-to-bigquery)

**Meet REST API — (B or C)**: `meetings.space.readonly` ("Read information about any of your Google Meet conferences"), `meetings.space.settings` — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)

**(C) Restricted, list only** — [Restricted scopes](https://support.google.com/cloud/answer/13464325)
- Gmail: `mail.google.com`, `gmail.readonly`, `gmail.metadata`, `gmail.modify`, `gmail.insert`, `gmail.compose`, **`gmail.settings.basic`, `gmail.settings.sharing`** (so per-user forwarding addresses, filters, delegates, send-as via the Gmail API are restricted).
- Drive: `drive`, `drive.readonly`, `drive.activity`, `drive.activity.readonly`, `drive.metadata`, `drive.metadata.readonly`, `drive.scripts`, `drive.meet.readonly` (so per-file sharing inventory via the Drive API is restricted).
- Chat: `chat.messages`, `chat.messages.readonly`, `chat.readonly`, `chat.delete`, `chat.import`.
- The restricted list contains **no** Admin SDK, Cloud Identity, Alert Center, Groups Settings, Chrome Management, Vault or Licence Manager scope — [Restricted scopes](https://support.google.com/cloud/answer/13464325)

### Inferences
- Alert Center gives Radar Google-computed security verdicts (leaked password, hijack, government attack, ransomware) to put verbatim in the briefing with "Google detected"; this fits "code computes, model explains" because the verdict is Google's evidence, not inferred.
- Policy API is the only non-restricted way to read *domain-level* settings (auto-forwarding allowed? IMAP on? unconfigured third-party apps allowed? Drive external sharing allowed to anyone?). Caveat: **super admin only**, so if the connecting admin is a delegated admin the call fails; Radar already detects super-admin status.
- Gmail per-user forwarding detail through the Gmail API is restricted; the audit-log event `email_forwarding_out_of_domain` and Policy `gmail.auto_forwarding` cover the same risk without a restricted scope.
- Reseller API remains closed to a direct-customer app (no direct statement of "direct customers excluded" found, but access is through authorized resellers), so plan type and price must stay admin-declared.

### Gaps
- Google publishes no public per-scope "sensitive vs non-sensitive" table; the scope reference says sensitive scopes show a "sensitive" indicator in the Cloud Console consent-screen configuration — [OAuth scopes list](https://developers.google.com/identity/protocols/oauth2/scopes). Classification of each new (B) scope must be read from Radar's own Cloud Console Data Access page.
- Which alert types are generated for Business Starter/Standard vs Enterprise was not found (the knowledge page refers to a separate "View alert details" page).
- Exact OAuth scope for the Allowlisted Domains API and for Chrome `countInstalledApps` not confirmed.
- No public API was found for the Security investigation tool or the security health page (not verified by a dedicated search).
- Domain Shared Contacts / Contacts, Workspace Events API admin use, and Admin Settings API status were not researched (Admin Settings API is legacy and was not checked).

---

## 5. 2025–2026 additions relevant to Radar

### Takeaway
Since 2025 Google added Gmail and Gemini audit logs to the Reports API (both readable with Radar's existing audit scope), richer login challenge data, Chat usage reports, Drive prefetch events, Policy API GA (Feb 2025) and DLP mutate (Jun 2026), and the Allowlisted Domains API (Aug 2026). The Admin SDK release-notes page has no 2026 entries.

### Cited Findings
- 14 Feb 2025 Chat usage reports + `conversation_read`; 17 Mar 2025 more login challenge types; 1 Jul 2025 Gemini audit events; 20 Aug 2025 Gmail audit events; 16 Sep 2025 Drive prefetch events; 30 Dec 2025 SKU rename to Google AI Pro for Education; no entries for 2026 — [Admin SDK release notes](https://developers.google.com/workspace/admin/release-notes)
- New applicationNames now in the enum: `workspace_studio`, `gemini_notebook`, `chrome_sync`, `takeout`, `admin_data_action`, `access_evaluation`, `profile`, `contacts`, `voice` — [activities.list](https://developers.google.com/workspace/admin/reports/reference/rest/v1/activities/list)
- Policy API GA 20 Feb 2025; DLP mutate 8 Jun 2026; Allowlisted Domains API GA 20 Aug 2026 — [Policy GA](https://workspaceupdates.googleblog.com/2025/02/policy-api-general-availability.html), [DLP mutate](https://workspaceupdates.googleblog.com/2026/06/introducing-workspace-policy-api-mutate-endpoints-for-DLP.html), [Allowlisted Domains](https://workspaceupdates.googleblog.com/2026/08/allowlisted-domains-api-now-generally-available.html)
- `is_super_admin`/`is_delegated_admin` usage params ended 15 Nov 2024 — [User accounts params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/users-accounts)
- Passkey counters (`num_passkeys_enrolled`, `num_users_with_passkeys_enrolled`) exist in accounts usage — [Customer accounts params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/customers-accounts)

### Inferences
- `takeout` and `admin_data_action` applications plus the "Customer takeout initiated" alert suggest data-exfiltration-by-export is now loggable; worth checking event lists before building.

### Gaps
- Event lists for the new 2025–2026 applicationNames were not fetched.
- I did not search the Workspace Updates blog exhaustively for 2026 Reports API parameter additions; the developer release notes page showed none.

---

## 6. Ranked top 15 feature ideas (value to SMB admin × scope cost)

### Takeaway
Ten of the top 15 need no new scope. The two new scopes worth a review are `apps.alerts` and `cloud-identity.policies.readonly`; `admin.directory.rolemanagement.readonly` is a distant third.

### Cited Findings (ranked; each cites the data source)
1. **Gemini seat used or not, per user (licence cost) — (A).** `gemini_in_workspace_apps` `feature_utilization` with `event_category` ≠ `inactive`, grouped by actor over 30/90 days, joined to Gemini SKUs (101068/101047). Caveat: data only from 2025-06-20, 180-day cap — [Gemini events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/gemini-in-workspace-apps), [SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products)
2. **Admin changes this week (security) — (A).** `admin` events `GRANT_ADMIN_PRIVILEGE`, `ASSIGN_ROLE`, `TURN_OFF_2_STEP_VERIFICATION`, `CREATE_EMAIL_MONITOR`, `REQUEST_MAILBOX_DUMP`, `CHANGE_APPLICATION_SETTING`, `UNSUSPEND_USER`, `VIEW_TEMP_PASSWORD`. Near-real-time, 6 months — [Admin user settings](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-user-settings), [lag](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times)
3. **Compromise signals from Google (security) — (A).** `login` `account_disabled_password_leak`, `account_disabled_hijacked`, `suspicious_login*`, `gov_attack_warning`, `user_signed_out_due_to_suspicious_session_cookie`, `risky_sensitive_action_blocked` — [Login events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/login)
4. **Files made public or shared outside, per user (security/compliance) — (A).** Drive events with `visibility_change=external` / `visibility=public_on_the_web|people_with_link`; trend via customer `drive:num_owned_items_with_visibility_public_*`. Caveat: Business/Enterprise only; high event volume — [Drive events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/drive), [Drive params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/customers-drive)
5. **Never-claimed accounts (licence cost) — (A).** `agreedToTerms=false` or `changePasswordAtNextLogin=true` with old `creationTime`; seat paid for an account nobody ever signed into — [users resource](https://developers.google.com/workspace/admin/directory/reference/rest/v1/users)
6. **Weak 2SV / no passkey on admins (security) — (A).** Per-user `num_passkeys_enrolled`, `num_security_keys`, `is_2sv_protected`, `num_roles_assigned` > 0. Lag 1–5 days — [User accounts params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/users-accounts)
7. **Legacy mail protocols (security) — (A).** `gmail:timestamp_last_imap/pop` (last 30 days) + `accounts:is_less_secure_apps_access_allowed` — [User Gmail params](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/users-gmail)
8. **Missing account recovery info (security/ops) — (A).** Empty `recoveryEmail`/`recoveryPhone`, especially on super admins; plus `recovery_*_edit` events — [users resource](https://developers.google.com/workspace/admin/directory/reference/rest/v1/users), [user_accounts events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/user-accounts)
9. **Apps users asked for / apps that actually pull data (security) — (A).** `token` `request` (requester_email) and `activity` (num_response_bytes) events; domain list via customer `accounts:authorized_apps`. Token lag a couple of hours — [Token events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/token), [Customer accounts](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/customers-accounts)
10. **Other paid add-ons idle (licence cost) — (A).** Voice, AppSheet, Vault Former Employee, Additional Storage, Cloud Identity Premium SKUs via `apps.licensing`, activity from `voice` audit / usage. Caveat: Voice/AppSheet usage signals not verified here — [SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products)
11. **Google's alerts in the briefing (security) — (B) `apps.alerts`.** Leaked password, suspicious login, phishing reclassification, device compromised, ransomware, primary admin changed, takeout initiated. All editions (v1beta1) — [Alert types](https://developers.google.com/workspace/admin/alertcenter/reference/alert-types), [guide](https://developers.google.com/workspace/admin/alertcenter/guides)
12. **Settings audit (security/compliance) — (B) `cloud-identity.policies.readonly`.** 2SV enforcement per OU, `gmail.auto_forwarding`, IMAP/POP, `api_controls.unconfigured_third_party_apps`, Drive external sharing, Marketplace allowlist, Meet external access, `gemini_app.unlicensed_user_access`. **Super admin only** — [Supported settings](https://docs.cloud.google.com/identity/docs/concepts/supported-policy-api-settings), [overview](https://docs.cloud.google.com/identity/docs/concepts/overview-policies)
13. **Storage pressure vs upgrade (licence cost) — (A).** `used_quota_in_percentage`, `num_users_used_quota_ge_80percent`, `team_drive_used_quota_in_mb`, Additional Storage SKU 101043 — [Customer accounts](https://developers.google.com/workspace/admin/reports/v1/reference/usage-ref-appendix-a/customers-accounts)
14. **Exact admin roles incl. group-inherited and time-bound (security) — (B) `admin.directory.rolemanagement.readonly`.** `assigneeType=GROUP`, `expirationDetails` — [roleAssignments](https://developers.google.com/workspace/admin/directory/reference/rest/v1/roleAssignments)
15. **Groups open to the internet / external members (security) — (B) `admin.directory.group.readonly` + `apps.groups.settings` (no read-only variant).** `whoCanJoin=ANYONE_CAN_JOIN`, `allowExternalMembers`, `whoCanPostMessage` public — [Groups Settings](https://developers.google.com/workspace/admin/groups-settings/v1/reference/groups)

### Inferences
- Items 1, 5 and 10 are licence-cost findings that sit directly on Radar's wedge (activity × SKU price) and need no scope review; item 1 is likely the best single new finding because Gemini add-ons are per-seat and now have a precise "used AI" event.
- Items 2, 3 and 8 overlap with Alert Center (item 11): building them from the audit log first gives most of Alert Center's value without a review; Alert Center adds Gmail phishing, device and ransomware detections that the audit log does not summarise.
- Item 12's super-admin requirement is a real UX constraint: Radar must degrade to "could not read settings" for delegated admins.
- Bundling items 11, 12, 14 into one verification submission would cost one review cycle (~10 days, one demo video), but the project's wind-down to end of 2026 makes any new review unlikely to pay back; the (A) items are the practical set.

### Gaps
- Sensitivity classification of `apps.alerts`, `cloud-identity.policies.readonly`, `admin.directory.rolemanagement.readonly`, `admin.directory.group.readonly`, `apps.groups.settings` is not published publicly; none is on the restricted list — [Restricted scopes](https://support.google.com/cloud/answer/13464325). Most likely sensitive (the four Admin SDK scopes Radar holds went through sensitive review), but confirm in the Cloud Console.
- No sampling caveats were found in the docs read; usage reports are daily aggregates, so "last 30 days" Gmail timestamps cap at 30 days of history.
