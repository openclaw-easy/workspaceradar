# Google Workspace security and compliance pain points for SMB admins with no security team

Researched 2026-11-05. Evidence grades used below:
- **Repeated**: two or more independent admin voices.
- **Anecdote**: one admin voice.
- **Vendor**: vendor marketing or vendor-written blog, weak evidence of pain.
- **Incident**: a documented breach that gives a reason to worry, not proof that SMB admins voice the worry.
- **Google doc**: Google's documentation, which is reliable on what the product does and says nothing on what admins feel.

## What do SMB admins worry about, and what do they do about it today?

### Takeaway
Admin voice is the weakest part of these notes: reddit.com is blocked for my search and fetch tools, so I read only two Reddit threads, through a third-party mirror, plus one Google community guide. No worry reached a strong "Repeated" grade from SMB admins. The best supported are knowing what is really shared externally, and being unable to investigate an incident on a non-Enterprise edition. Third-party OAuth and shadow AI has the strongest incident case but only vendor-grade pain evidence.

### Cited Findings

**Method limits**
- `reddit.com` was refused by the search tool ("not accessible to our user agent"). I did not try to get around that block. r/gsuite, r/googleworkspace, r/sysadmin and r/msp were therefore not searched directly, and I hold no r/msp evidence at all.
- The two Reddit threads below come from `reddit.sentinel-team.org`, a third-party "Reddit Sentiment Analyzer" that archives posts. I read them through a summarising fetch, so they are paraphrases, not quotes. Treat them as leads to re-check on Reddit itself.

**Summary by worry**

| Worry | Evidence grade | What admins do today | Detectable with the four scopes? (details in question 3) |
|---|---|---|---|
| Risky third-party OAuth apps, shadow AI | Incident + Vendor; one anecdote of an admin locking it down | Manual review in API controls, default-deny, GAM, paid tools | Yes, strong |
| External Drive sharing, public links | Anecdote (detailed) + Vendor + a paid one-off product | Log filters, GAM export, blocking external sharing outright, paid audit | Yes for changes in the last 6 months; no for a full current inventory |
| Investigating account takeover | Anecdotes (one in education) + Google doc | Alert center, logs, GAM; Google support will not investigate | Yes, strong |
| 2SV rollout, lockouts | Second-hand reports + Google doc | Staged rollout by group or OU, exemption groups | Yes, strong |
| Super admin sprawl | Almost none as voiced pain; one reply, one vendor blog | Not established | Yes |
| Phishing | No SMB admin voice found | Built-in Gmail protection | Mostly after the fact only |
| DMARC/SPF/DKIM | Anecdote + Google requirements + a crowded tool market | Manual DNS, cheap monitoring tools | Yes, with no Google scope at all |
| Gemini data exposure | Vendor; one disputed press story; no SMB voice | Per-OU feature limits | Usage only |
| Cyber insurance questionnaires | Insurer form + vendor guides; nothing specific to Workspace | Screenshots, attestations | Yes, as evidence for the 2SV and admin questions |
| ISO 27001, NIS2, GDPR evidence | Vendor | Paid platforms or consultants | Partly; settings need the Policy API |

**Admin voice**
- **External sharing, Google community guide (about 17 months old according to the search snippet, so roughly 2025; I could not see a date on the page).** The author writes that in the File Exposure dashboard "you can even filter for the category of External, and still files show up that you know aren't shared externally", and notes the report "is not available for all Workspace editions". The cause given is that Google also tags content with the potential to be shared externally, such as files shared with a group that allows external members. The workaround is scripting: "I like GAM, which is free and open source, but the paid service GAT+ could probably do it too." — [Google Workspace Admin Community guide](https://support.google.com/a/community-guide/349885635/how-can-i-see-which-drive-files-are-truly-shared-externally?hl=en-IE). Single author, but specific and first-hand.
- **Small business of about 10 users moving from Office 365 (June 2026 snapshot, Anecdote).** They asked for blind spots. They had already blocked external sharing tenant-wide, required IT approval for third-party apps and OAuth, and set up DKIM, SPF and DMARC at `p=quarantine`. A reply advised adding DMARC `rua` reporting and moving to `p=reject`, requiring hardware keys for super admins (who may be exempt from some Context-Aware Access flows), turning on Alert Center notifications, and exporting audit logs outside Google because default retention may be too short. Another reply recommended GAM — [mirror of the Reddit thread "Help with GMS"](https://reddit.sentinel-team.org/posts/1ts45pe/snapshots/2026-06-05T22%3A28%3A05.813233Z). This admin uses Context-Aware Access and DLP rules, which are not on Business editions, so they are not on the Business tier most of our buyers use.
- **K-12 districts deciding whether to pay (January 2026 snapshot; education, so outside our segment).** A commenter supporting seven districts says one district dropped paid licensing and its admins now rely on GAM scripting instead of the security center. Another says a superintendent's email was hacked despite two-factor authentication, and that this was the tipping point for needing investigation tools — [mirror of "Google workspace paid or free", r/k12sysadmin](https://reddit.sentinel-team.org/posts/1qd9qnq/snapshots/2026-01-20T08%3A21%3A05.424514Z).
- **Security dashboard access (undated; search snippet only, the page returned 404 when fetched).** An admin with full privileges got an error opening the Security dashboard, and a reply said it could be clearer that an upgrade is needed — [Google Cloud Community thread](https://www.googlecloudcommunity.com/gc/Workspace-Q-A/I-cannot-access-the-Security-dashboard/td-p/396534/page/2).
- **2SV lockouts (second-hand only).** A third-party blog describes a Google forum thread in which an admin was shut out after a 2SV policy change. I could not reach the original thread — [Workalizer on dev.to, seen as a search snippet](https://dev.to/workalizer/the-admin-lockout-paradox-regaining-control-of-your-google-workspace-dashboard-4kh).

**Why the worry is reasonable (Incident and Google docs)**
- Google's threat intelligence team says UNC6395 used stolen "Drift Email" OAuth tokens on 9 August 2025 to reach email in a small number of Workspace accounts, and stressed that Workspace itself was not compromised — [Google Threat Intelligence, seen as a search result](https://cloud.google.com/blog/topics/threat-intelligence/data-theft-salesforce-instances-via-salesloft-drift?hl=en).
- A Vercel employee trialled Context.ai's consumer AI app and granted it OAuth access to their Workspace account. Context.ai was later compromised and the attacker used stored tokens to reach that account. The write-up recommends default-deny OAuth consent and regular audits of connections, but it is sponsored by Push Security (April 2026) — [BleepingComputer, sponsored post](https://www.bleepingcomputer.com/news/security/learning-from-the-vercel-breach-shadow-ai-and-oauth-sprawl/).
- Google Workspace Support says it can't investigate alerts from suspicious login activity because user activity logs are sensitive, so the admin has to do it. Google's steps are: review User log events, check Admin audit logs if an admin is affected, check OAuth and Groups logs, look for malicious forwarding, revoke tokens and remove app passwords — [About admin alerts for suspicious login activity](https://support.google.com/a/answer/7102416?hl=en); [Identify and secure compromised accounts](https://support.google.com/a/answer/2984349?hl=en) (both seen as search results). That is a long list for a person with no security team.
- Google publishes guidance on avoiding lockouts when 2SV is enforced: enforcement that waits until users enrol, an enrolment period for new users, an exemption group, and a warning that changing the 2SV policy can lock users out — [Avoid account lockouts](https://knowledge.workspace.google.com/admin/security/avoid-account-lockouts-when-2-step-verification-is-enforced-by-your-organization) (search result).
- Gmail requires SPF or DKIM from all senders. It requires SPF, DKIM and DMARC from bulk senders of about 5,000 or more messages a day, and `p=none` satisfies that. One Gmail help page says enforcement ramped up from November 2025 with temporary and permanent rejections — [Email sender guidelines](https://support.google.com/mail/answer/81126?hl=en); [FAQ](https://support.google.com/mail/answer/14229414?hl=en) (search results). Most SMBs are below the DMARC threshold, so for them DMARC is advice, not a Gmail requirement.

**Gemini**
- Google says Gemini has the same access to Workspace data as the user, and that features can be limited per OU — [Google support](https://support.google.com/a/users/answer/17010577?hl=en) (search result).
- The oversharing argument, that Gemini does not bypass permissions but makes existing access more powerful, comes from vendors selling cleanup tools (Vendor) — [DoControl](https://www.docontrol.io/blog/gemini-access-google-drive); [Aurascape](https://aurascape.ai/?p=7420) (search results).
- Press reported a claim attributed to Kevin Bankston that Gemini read Drive documents without permission, and Tom's Hardware's headline says Google disputes it. I did not read Google's full reply — [Techzine](https://www.techzine.eu/news/privacy-compliance/122274/update-google-gemini-reads-drive-files-without-permission/); [Tom's Hardware](https://www.tomshardware.com/tech-industry/artificial-intelligence/gemini-ai-caught-scanning-google-drive-hosted-pdf-files-without-permission-user-complains-feature-cant-be-disabled) (search results).

**Insurance and compliance**
- A Beazley cyber application (priced in GBP, so UK; I could not see its date) asks "Do you require multi-factor authentication (MFA) for all user's access to web-based emails?" and, for applicants with revenue above £1m, asks the same about remote access to the network — [Beazley application form](https://beazley.com/globalassets/product-documents/app-form/beazley-cyber-insurance-application-long-sub-20m.pdf). This is a real insurer document, not marketing, but only one form.
- Vendor guides call confirming email MFA without confirming admin MFA a common attestation mistake, and tell applicants to be ready to show configuration screenshots — [ifeeltech checklist](https://ifeeltech.com/downloads/cyber-insurance-checklist-2026.pdf); [Proton](https://proton.me/business/blog/cyber-insurance-requirements) (search results; I cannot match each statement to one of these two with certainty, so re-check before quoting). The detailed evidence guides I found are for Microsoft 365, not Workspace — [o365hq](https://o365hq.com/md/blog/cyber-insurance-questionnaire-the-microsoft-365-evidence-that-answers-each-question).
- NIS2 reaches medium-sized and larger entities in listed sectors, plus some regardless of size, such as DNS service providers and qualified trust service providers — [NIS2 text, EUR-Lex](https://eur-lex.europa.eu/eli/dir/2022/2555/2022-12-27/eng). Fewer than 50 employees and turnover or balance sheet under €10m is "small" — [EU SME definition](https://eur-lex.europa.eu/EN/legal-content/summary/micro-small-and-medium-sized-enterprises-definition-and-scope.html). So most of our 5 to 50 user customers are outside NIS2 unless a sector exception applies; customers of 50 to 300 users in listed sectors may be inside. This is my reading, not legal advice.
- A Workspace reseller says Google secures the cloud while NIS2 leaves cyber hygiene and asset management with the customer (Vendor) — [Revolgy](https://www.revolgy.com/insights/blog/nis2-is-here-a-practical-guide-for-google-workspace-users). GAT Labs says Workspace logs lack the depth these frameworks need, and it sells the fix (Vendor) — [GAT Labs](https://gatlabs.com/soc2-iso27001-google-workspace/). ISMS.online says NIS2 and ISO 27001:2022 both need evidence that MFA is enforced (Vendor) — [ISMS.online](https://www.isms.online/nis-2/implementing-guidance/access-control/mfa-scope/). Help Net Security recommends exportable logging evidence and quarterly reviews of dormant accounts and over-privileged roles — [Help Net Security, 2026-09-01](https://www.helpnetsecurity.com/2026/09/01/nis2-credential-compliance-before-audit/).

### Inferences
- GAM appears in all three first-hand sources I read in full (the community guide and both Reddit threads), as the free tool people fall back on. It takes command-line skill, which fits the "no security team" buyer poorly. "What you would otherwise script in GAM" is a usable product frame.
- Evidence requests from insurers and auditors are about dated proof of settings and coverage. That fits a weekly scanner with stored history better than it fits the Admin console.
- Super admin sprawl looks like a best-practice item rather than a pain admins voice. The related fear I can support is having only one super admin and being locked out.

### Gaps
- No direct evidence from r/gsuite, r/googleworkspace, r/sysadmin or r/msp. Someone with Reddit access should read these threads by hand before any of the anecdotes above are quoted publicly.
- No survey sizes how common any of these worries is among 5 to 300 user Workspace customers.
- No SMB admin voiced phishing or Gemini exposure in anything I could read. This shows only that I did not find it, not that they don't worry.
- A German NIS2 status check is needed: the only BSI page in my results described stalled transposition and looks dated. I found no national guidance for small companies.
- Works council or employee-monitoring limits on login and Drive log analysis in the EU were not researched.

## What do they say the Admin console or Security Center handles poorly, and what is locked to Enterprise?

### Takeaway
Business Starter, Standard and Plus get Alert center and the Audit and investigation tool, but not the Security investigation tool, security dashboard or security health page. Those start at Enterprise Standard. The complaints I could find are about false "external" counts, event logs that show history rather than current state, and the 6-month retention.

### Cited Findings

**Edition matrix, from Google's own comparison pages (read 2026-11-05)**

| Feature | Starter | Standard | Plus | Enterprise Standard / Plus |
|---|---|---|---|---|
| Alert center | Yes* | Yes* | Yes* | Yes |
| Audit and investigation tool (log events) | Yes* | Yes* | Yes* | Yes |
| Drive data protection insights report | Yes† | Yes† | Yes† | Yes |
| Security investigation tool | No | No | No | Yes |
| Security dashboard reports | No | No | No | Yes |
| Security health page | No | No | No | Yes |
| Security advisor | No | No | Yes† | Not checked |
| Context-Aware Access | No | No | No | Not checked for this table |
| Advanced data exports | No | No | No | Not checked; "Export reports to BigQuery" is Yes |
| Vault for email/IM eDiscovery and archiving | No | No | Yes† | Not checked |
| Single data-at-rest region policy | No | Yes | Yes | Not checked |
| Admin, Calendar, Chat, Chrome, Drive, Groups, Keep, Meet, Vault log events | Yes* | Yes* | Yes* | Yes, through the investigation tool |
| Gmail, OAuth, Rule, SAML, Takeout, User, Device and other log events | Yes† | Yes† | Yes† | Yes, through the investigation tool |
| Access Transparency log events; "Gmail messages", "Users events" and "Devices events" data sources | No | No | No | Not checked for each one |

\* Needs business email sign-up or domain verification. † Needs domain verification.
Sources: [Compare Business editions](https://knowledge.workspace.google.com/admin/getting-started/editions/compare-business-editions?hl=en); [Compare Enterprise editions](https://knowledge.workspace.google.com/admin/getting-started/editions/compare-enterprise-editions?hl=en). "Not checked" means I did not confirm that cell. The page text was extracted by a summarising fetch, and some tables lost their column markers, so confirm any row before quoting it.

- The Security investigation tool's supported editions are "Frontline Standard and Frontline Plus; Enterprise Standard and Enterprise Plus; Education Standard and Education Plus; Enterprise Essentials Plus; Cloud Identity Premium" — [About the security investigation tool](https://knowledge.workspace.google.com/admin/security/about-the-security-investigation-tool?authuser=0). This resolves the conflict in my search results: Enterprise Essentials Plus is included.
- Starting an investigation from an alert is available only to Enterprise customers, and so is taking remediation steps from it — [Alert center help](https://knowledge.workspace.google.com/admin/security/about-the-alert-center).
- All other editions can set up alerts on log data using reporting rules. Those rules can't use some filters, including Domain, IP address, Recipients, and old and new values — [Drive log events](https://knowledge.workspace.google.com/admin/reports/drive-log-events).
- Retention is 6 months for Login, Admin, OAuth token, Drive, Gmail, Gemini and Groups log events. Lag is near real time for most, up to a few hours for OAuth token, 1 to 5 days for the Accounts report, and 1 to 3 days for Drive and Gmail reports — [Data retention and lag times](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times?authuser=77&hl=en).
- Not all Drive activity is logged. Takeout downloads, offline cache downloads, some print events and views in Drive for web are missing, and "Most Drive audit events are logged only for files owned by users with supported editions" — [Drive log events](https://knowledge.workspace.google.com/admin/reports/drive-log-events).
- The File exposure report sits in the Security dashboard, so it falls under the "No" row for Business — [File exposure report](https://support.google.com/a/answer/7491249?hl=en) (search result), combined with the matrix above.
- Complaints: inflated "external" results, and that log exports hold only event history and so miss older shares, whereas the API shows actual current sharing — [Google community guide](https://support.google.com/a/community-guide/349885635/how-can-i-see-which-drive-files-are-truly-shared-externally?hl=en-IE). Retention too short for later investigations — [mirror of "Help with GMS"](https://reddit.sentinel-team.org/posts/1ts45pe/snapshots/2026-06-05T22%3A28%3A05.813233Z).
- Vendors claim the console lacks automatic alerts for new third-party app connections. This is sales material, so verify it before using it — [DoControl](https://www.docontrol.io/blog/shadow-apps-google-workspace-security) (search result). An admin can in fact restrict apps to Trusted, Limited, Blocked or Specific Google data under API controls, and the page does not limit these settings by edition — [Control which apps access Google Workspace data](https://knowledge.workspace.google.com/admin/apps/control-which-apps-access-google-workspace-data).

### Inferences
- Moving from Business to Enterprise is the native answer, and it is a large jump for a small company. One reseller-sourced listing puts Enterprise Standard at $27 per user per month on a one-year commitment — [UC Today, search result](https://www.uctoday.com/unified-communications/google-workspace-pricing-what-does-google-workspace-cost/). Confirm the price on Google's site before quoting it. That gap is the opening for a cheap third-party view of data Business admins already own.
- Business admins already hold the raw logs through the Audit and investigation tool. What they lack is the digest, the correlation and the history beyond 6 months. A product does not need new data to fill that gap, so this fits WorkspaceRadar's existing scopes.
- For EU customers, Business Starter's lack of a data-region policy is worth watching as a compliance question, though I found no admin raising it.

### Gaps
- I found no complaint thread from a Business-tier admin that names Security Center directly, apart from the undated Google Cloud Community snippet.
- Which alert types fire on which edition: the Alert center page sends readers to "View alert details", which I did not read.

## Which of these can be detected using only the four scopes?

### Takeaway
Most of the list can be detected, and two findings stand out. A customer usage parameter, `authorized_apps`, lists third-party apps and their user counts with no new scope. Drive log events are documented as available on all three Business editions. A current inventory of all shared files needs a restricted Drive scope, so it stays out of reach, and only sharing changes from the last 6 months can be seen.

### Cited Findings

**API facts**
- `activities.list` requires `admin.reports.audit.readonly`. Its applications include `login`, `admin`, `token`, `drive`, `gmail`, `groups`, `groups_enterprise`, `user_accounts`, `rules`, `saml`, `mobile`, `takeout`, `gemini_in_workspace_apps`, `gemini_notebook`, `context_aware_access`, `admin_data_action` and `workspace_studio`. `drive` and `keep` are marked as Business and Enterprise customers only. Activity records carry an `ipAddress` field — [activities.list](https://developers.google.com/workspace/admin/reports/reference/rest/v1/activities/list).
- Customer usage reports need `admin.reports.usage.readonly` — [customerUsageReports.get](https://developers.google.com/workspace/admin/reports/reference/rest/v1/customerUsageReports/get).

**Drive log on Business editions: documented yes, with one conflicting source**
- Google's table marks Drive log events as available on Business Starter, Standard and Plus, with business email sign-up or domain verification — [Compare Business editions](https://knowledge.workspace.google.com/admin/getting-started/editions/compare-business-editions?hl=en).
- A GAT+ FAQ snippet in my search results said Drive Events are not available on Business Starter, but the page text I then downloaded did not contain that statement and its footer stops at 2024 — [GAT Labs FAQ](https://gatlabs.com/knowledge/tech-tips/faqs-features-not-available-based-on-google-plan/). I give Google's page more weight.
- A Google help page says "If your Google Workspace edition supports it, you can use the Reports API", without listing editions — [Gemini log events help](https://knowledge.workspace.google.com/admin/reports/gemini-for-workspace-log-events). So UI availability does not fully prove API availability. **One `activities.list` call with `applicationName=drive` on the owner's own Business Starter tenant would settle it.** I did not run this.

**Detection matrix**

| Worry | Signal available now | Scope already held | What it cannot do |
|---|---|---|---|
| Third-party app inventory | Customer `accounts:authorized_apps`: "List of third party applications with access to users' data under any scope. Includes the number of users per application." ([customer accounts usage](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/customer/accounts)); per-user `num_authorized_apps` ([user accounts usage](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/user/accounts)) | usage | I have not seen its live payload or field names. The docs describe no scope detail or which users, and the lag is 1 to 5 days |
| New grants, scopes per app, who granted | `token` events `authorize`, `revoke`, `deny`, `request`, `activity`, with `app_name`, `client_id`, `scope`, `scope_data`; `activity` adds `api_name`, `method_name`, `num_response_bytes` ([token](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/token)) | audit | Grants older than 6 months are not in the log. No "verified" field. AI-app classification would be our own list |
| Changes to app access policy | `admin` events `ADD_TO_TRUSTED_OAUTH2_APPS`, `ADD_TO_BLOCKED_OAUTH2_APPS`, `BLOCK_ALL_THIRD_PARTY_API_ACCESS`, `UNBLOCK_ALL_THIRD_PARTY_API_ACCESS` ([security settings](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-security-settings)); `AUTHORIZE_API_CLIENT_ACCESS`, `REMOVE_API_CLIENT_ACCESS` for domain-wide delegation ([domain settings](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-domain-settings)) | audit | Shows changes only, not the current setting |
| External sharing and public links | `drive` events `change_user_access`, `change_document_visibility`, `change_document_access_scope`, `change_owner`, `sheets_import_range`, with `visibility` (values include `people_with_link`, `shared_externally`, `public_on_the_web`), `target_user`, `owner`, `doc_title` ([drive](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/drive)); aggregate `num_owned_items_with_visibility_{public,anyone_with_link,shared_externally}_{added,delta,removed}` ([customer drive usage](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/customer/drive)) | audit, usage | No current inventory. Google's "shared externally" also includes groups that allow external members |
| 2SV rollout | `is_2sv_enrolled`, `is_2sv_enforced`, `is_2sv_protected`, `num_security_keys`, `num_passkeys_enrolled`; customer `num_users_2sv_*`; `login` events `2sv_enroll`, `2sv_disable`; `admin` events `ENFORCE_STRONG_AUTHENTICATION`, `CHANGE_TWO_STEP_VERIFICATION_GRACE_PERIOD_DURATION`; Directory `isEnrolledIn2Sv`, `isEnforcedIn2Sv` ([Directory users](https://developers.google.com/workspace/admin/directory/reference/rest/v1/users)) | usage, audit, directory | Exemption group membership is not shown |
| Super admin sprawl | Directory `isAdmin`, `isDelegatedAdmin`; `num_roles_assigned`; `admin` events `GRANT_ADMIN_PRIVILEGE`, `REVOKE_ADMIN_PRIVILEGE`, `GRANT_DELEGATED_ADMIN_PRIVILEGES` ([user settings](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-user-settings)), `ASSIGN_ROLE`, `UNASSIGN_ROLE`, `CREATE_ROLE` ([delegated admin](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-delegated-admin-settings)) | directory, audit, usage | The usage parameters `is_super_admin` and `is_delegated_admin` ended 2024-11-15. Details of a role's privileges need another scope |
| Risky admin actions | `GENERATE_2SV_SCRATCH_CODES`, `VIEW_TEMP_PASSWORD`, `CHANGE_PASSWORD`, `UNENROLL_USER_FROM_STRONG_AUTH`, `CREATE_EMAIL_MONITOR` ([user settings](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-user-settings)) | audit | These match the abuse pattern Palo Alto describes ([Palo Alto, search result](https://www.paloaltonetworks.com/blog/?p=360729)) |
| Account takeover, suspicious logins | `login` events `suspicious_login`, `suspicious_login_less_secure_app`, `suspicious_programmatic_login`, `user_signed_out_due_to_suspicious_session_cookie`, `account_disabled_password_leak`, `account_disabled_hijacked`, `gov_attack_warning`, `risky_sensitive_action_allowed`, `risky_sensitive_action_blocked`, `login_failure`, `login_challenge`, `recovery_email_edit`, `recovery_phone_edit`, `password_edit` ([login](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/login)) | audit | Geolocating an IP would need a separate data source |
| Phishing | `gmail` application, event `delivery`; each request is limited to a 30-day window ([gmail](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/gmail)). The Gmail log help lists spam classification, DKIM and SPF domains, and also subject and recipients ([Gmail log events](https://knowledge.workspace.google.com/admin/reports/gmail-log-events)) | audit | API availability on Business is unconfirmed. This is message-level data. After-effects (a new forwarding rule, a new OAuth grant, a recovery change) are safer signals |
| DMARC, SPF, DKIM | Public DNS lookups of SPF and DMARC records on the customer's domains | **None needed** | The DKIM selector can vary; Google's help says to read it from a message header ([Set up DKIM](https://support.google.com/a/answer/174126?hl=en)). Aggregate reports go to the `rua` mailbox, which we can't read |
| Gemini use | `gemini_in_workspace_apps` event `feature_utilization`, with `action` and `feature_source`; rolling 180 days, available from 2025-06-20 ([Gemini events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/gemini-in-workspace-apps)) | audit | I saw no parameter showing which files Gemini read, and I did not read every parameter. Edition availability through the API is unconfirmed |
| Insurance and audit evidence | Dated 2SV coverage, admin list, login events and sharing changes, stored by us beyond 6 months | all | Proof of settings (for example that 2SV is enforced at OU level) needs the Policy API, although per-user `is_2sv_enforced` covers much of it |

**Further scopes a feature would need**

| Scope | What it gives | Classification | Status |
|---|---|---|---|
| `admin.directory.user.security` | `tokens.list`, each user's current tokens; it is the only scope listed for that call ([tokens.list](https://developers.google.com/workspace/admin/directory/reference/rest/v1/tokens/list?hl=th)) | Not confirmed. A third-party guide says no `admin.directory.*` scope is on the restricted list ([unified.to, search result](https://docs.unified.to/skills/google-workspace-directory-oauth-app/SKILL.md)), so probably sensitive; check the Cloud console | Described as "Manage data access permissions for users on your domain" ([scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)). I found no read-only variant, and the same resource has a delete method ([Python client docs](https://googleapis.github.io/google-api-python-client/docs/dyn/admin_directory_v1.tokens.html)), which sits badly with the read-only story |
| `apps.alerts` | Alert Center API: phishing, suspicious login and similar alerts ([alerts.list](https://developers.google.com/workspace/admin/alertcenter/reference/rest/v1beta1/alerts/list)) | Not confirmed | Lets us reuse Google's own detections, which Business editions do get |
| `cloud-identity.policies` family | Policy API: read-only view of settings such as `security.two_step_verification_enforcement` and `drive_and_docs.external_sharing`; super admin only ([concepts](https://docs.cloud.google.com/identity/docs/concepts/policy-api-concepts?hl=en); [setup](https://cloud.google.com/identity/docs/how-to/setup-policies)) | Not confirmed | The natural fit for a settings audit. The scopes list describes the readonly form as "See policies in your Cloud Identity Organization." [Workspace Updates, 2024](https://workspaceupdates.googleblog.com/2024/10/audit-security-settings-policy-api-open-beta.html?hl=fr) ties it to CISA's baselines |
| `admin.directory.rolemanagement.readonly` | Role details, "View delegated admin roles for your domain" ([scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)) | Not confirmed | Optional refinement of admin findings |
| `admin.directory.domain.readonly` | All customer domains, for DNS checks ([scopes list](https://developers.google.com/identity/protocols/oauth2/scopes)) | Not confirmed | Probably avoidable by taking domains from user email addresses |
| `drive.metadata.readonly`, `drive.readonly`, `drive.activity.readonly` | Current sharing state per file | **Restricted**, per Google's Drive scope table ([Drive API scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth)). The security assessment recurs at least every 12 months ([restricted scope verification](https://developers.google.com/identity/protocols/oauth2/production-readiness/restricted-scope-verification)) | Out, under CLAUDE.md §3 and Rule 1 |

- Repo note: Google's approval email of 2026-11-05 says any new scope, or any change to the OAuth consent screen configuration, needs a new verification request — `docs/OAUTH-VERIFICATION.md`.

### Inferences
Suggested order for what to build, based on evidence and on no new scope being needed:
1. **Third-party app inventory with AI labels** from `authorized_apps` plus `token` events: "these apps can read your staff's mail or Drive, and 3 of them are AI tools". It has the best incident story and no new scope, and it deepens the per-user count the app already has. Test the `authorized_apps` payload on a real tenant first.
2. **Account-takeover digest**: suspicious login, followed by a recovery change, forwarding rule or OAuth grant for the same user within a short window. It answers the "Google support won't investigate" problem, and the correlation is what Business admins lack.
3. **External sharing changes**: "this week, 14 files went public or anyone-with-link, and here are the owners". The copy must say it covers changes in the last 6 months, not everything ever shared, and it must not repeat Google's inflated "external" label without explanation.
4. **2SV rollout tracker and admin change feed**: low effort, and they feed item 6.
5. **DNS check for SPF, DMARC and DKIM**: no scope and cheap to build, but the market is crowded. Treat it as a checklist item, not a paid feature.
6. **Dated evidence pack** for insurance questionnaires and ISO work. History beyond 6 months is something Business editions' logs do not offer: retention is 6 months, and BigQuery export appears only on the Enterprise comparison page.

Privacy and approval points:
- `doc_title`, `target_user`, IP addresses and Gmail subjects are personal or confidential data. Storing them changes `docs/DATA-INVENTORY.md`, the privacy policy and the DPA. It could also be done aggregate-first, keeping file titles only for a short time.
- Using the `drive` or `gmail` application under the same `admin.reports.audit.readonly` scope does not add a scope, so by the wording of Google's email no new request is triggered. But the approved justification text may not describe that use. I did not confirm whether Google expects an update, so re-read the justification first.
- Gmail delivery data is the one to avoid at first: no restricted scope is involved, but it would sit badly with a promise of not reading content, and it adds little beyond the after-effect signals.

### Gaps
- Sensitive or restricted status of `admin.directory.user.security`, `apps.alerts`, `cloud-identity.policies*`, `admin.directory.rolemanagement.readonly` and `admin.directory.domain.readonly`: Google's scope list does not mark individual Admin SDK scopes, and the OAuth consent screen in the Cloud console is the authority. Nothing was changed in the console.
- The live payload of `authorized_apps`: its fields, whether it is populated on Business editions, and whether it includes Google's own apps or only third-party ones.
- Whether the Reports API returns `drive`, `gmail` and `gemini_in_workspace_apps` data on Business Starter, Standard and Plus. Test on the owner's tenant and a Standard or Plus tenant if one is available.
- The `groups` appendix was downloaded but not read, so I can't say whether external-member changes are detectable there.

## Do customers pay for this, and what do SMB-oriented tools charge?

### Takeaway
Vendors publish SMB-reachable prices for Workspace-focused tools: about €1.33 to €4 per user per month on GAT's annual plans (before its €500 minimum) and $4 to $6 on Material (plus a Shared Drive fee). DMARC monitoring starts around €36 per month at EasyDMARC, and a one-off sharing audit costs $147. Published prices show that people sell this, not that small companies buy it: I found no SMB purchase or conversion data.

### Cited Findings

| Tool | Focus | Price seen | Source quality |
|---|---|---|---|
| GAT Labs | Workspace audit and admin suite | Per user per year: Essential €16, Essential + €20, Admin €24, Secure €34, Sentinel €48; "€500 minimum annual charge" per small domain; new pricing from 2027-01-01 | [Vendor page](https://gatlabs.com/pricing/) |
| Material Security | Email threats, OAuth inventory, file-sharing controls | Essentials $4, Advanced $6 per user per month billed annually, plus a Shared Drive fee with an unstated minimum; ATO Resilience $3 add-on or $5 standalone; self-serve trial | [Vendor page](https://material.security/pricing) |
| Nudge Security | SaaS and AI discovery, OAuth risk | Up to 150 users $750/month flat billed annually; 150 to 1,500 users $5/user/month | [Vendor page](https://www.nudgesecurity.com/pricing) |
| Workspace Audit (AppsEDU) | Security settings audit | From $950/year; the education tiers listed are $950, $1,450, $2,450. Capterra and FitGap disagree about a free trial | [G2](https://www.g2.com/products/workspace-audit/pricing), [Capterra UK](https://www.capterra.co.uk/software/1084270/Workspace-Audit) (search results) |
| ITGenius | One-off Drive permissions audit, up to 50 users | $147 one-time; excludes monitoring, third-party app audit and compliance certification | [Vendor page](https://www.itgenius.com/quickfix/google-drive-permissions-audit/) |
| EasyDMARC | DMARC | €44.99/month or €35.99/month billed annually (2 domains); Premium €89.99 or €71.99; no free plan listed | [Vendor page](https://easydmarc.com/pricing) |
| Other DMARC tools | DMARC | dmarcian from $19.99/month, Red Sift OnDMARC from $9/month, Valimail from $5,000/year | [FitGap](https://us.fitgap.com/search/dmarc-software), aggregator, search result |
| Other DMARC tools | DMARC | DMARCTrust $19 and $49/month | [G2, vendor-supplied](https://www.g2.com/products/dmarctrust/pricing), search result |
| Guardz | MSP security platform | Per user, price not published ("Contact us to get exact pricing for your MSP"). The pricing page does not mention Google Workspace | [Vendor page](https://guardz.com/pricing/) |
| Vanta, Drata | Compliance automation | About $7,500 to $15,000 a year at entry level, audit fees extra; third-party estimates that disagree | [UnderDefense](https://underdefense.com/blog/vanta-pricing/), [soc2auditors](https://soc2auditors.org/insights/vanta-pricing/), [knowlee](https://www.knowlee.ai/blog/tools/drata-pricing-2026) (search results) |

- A G2 reviewer called Workspace Audit's pricing high for tight budgets, according to a search summary — [G2](https://www.g2.com/products/workspace-audit/pricing). I did not read the review myself. Single anecdote.
- Repo context, checked 2026-09-23 and not re-checked: Workspace Audit grew to 35,000+ seats with the same 33 ratings, which CLAUDE.md §5 reads as a warning that seat counts do not show customers.

### Inferences
- Worked examples on list prices, at 20 users: Nudge is $37.50 per user per month, and GAT's €500 minimum works out at about €2 per user per month. Nudge's flat fee puts it out of reach for very small companies, leaving an opening below it. GAT is the nearest priced comparison, and its modules are bought through a quote.
- At 150 users Nudge falls to $5 per user per month, so WorkspaceRadar would meet real competition at the upper end of our range.
- DMARC tools charge per domain and sending volume, not per user, and start from under $20 a month. A bundled DNS check gives little pricing power.
- A one-off audit at $147 for up to 50 users suggests that an SMB's willingness to pay for a single look may be small. A recurring price needs a recurring reason, and weekly change detection is that reason.
- Security is probably better sold as a reason to keep paying than as a separate price, since savings already justify the first purchase. This is judgement, not evidence.

### Gaps
- No data on how many 5 to 300 user companies buy these tools, or on churn or conversion. Marketplace seat counts do not answer it.
- Spin.AI, Patronum, CloudM and DoControl prices were not obtained. The only GAT figures are from its own page, whose second, unlabelled price column is probably monthly.
- No evidence on whether an insurer gives a discount for evidence from a tool like this, or whether a questionnaire ever made a small Workspace admin buy one.
