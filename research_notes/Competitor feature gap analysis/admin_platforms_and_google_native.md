# Google Workspace admin / SaaS-management platforms and Google's native Admin console: licence, offboarding and SMB features (research as of 2026-11-19)

Scope: licence management, offboarding and SMB-relevant features of GAT Labs, BetterCloud, CloudM, Patronum, gPanel, Florbs, Zluri, Torii, Zylo, CloudEagle, Lumos, Josys, Productiv and Spendflo (Google Workspace parts only), plus what Google's Admin console now does natively. Reddit was not used. Vendor pages are vendor claims, not independently verified. Where a page had no date, the date given is the date it was read (2026-11-19).

## 1. What each platform offers for inactive-user detection, reclamation, offboarding, onboarding, scheduling, approvals, audit, reports, renewals, chargeback, HRIS, Slack/Teams and ticketing

### Takeaway
The Google-only admin tools (GAT Flow, BetterCloud, CloudM, Patronum, gPanel, Florbs) compete on **offboarding workflow breadth**: data transfer, mail forwarding and delegation, group removal, device wipe, Archived User assignment, delays and approvals. Their licence features are mostly "reclaim on offboarding", and they publish almost nothing on the inactivity signal or on pricing licences in currency. The multi-SaaS platforms (Zluri, Torii, Zylo, CloudEagle, Lumos, Spendflo, Josys) do usage-based harvesting, renewal calendars and HRIS-triggered deprovisioning across many apps. They are quote-only and aimed at mid-market and enterprise buyers. Where a signal is named, it is last-login (Lumos, Spendflo) or vaguely "usage" (Zylo, Zluri). CloudEagle is the exception: it claims activity monitoring across Gmail, Drive and Meet.

### Cited Findings

**GAT Labs (GAT+, GAT Flow, Unlock)**
- Product structure: GAT+ (audit, management, security, alerts, reporting) is required for Unlock. Unlock (multi-party approval of admin actions) is required for Flow (onboarding, offboarding and modification workflows) and FlowHR (HR tasks such as team transfers) — [GAT Labs pricing](https://gatlabs.com/pricing/)
- GAT Flow can "trigger offboarding from HR signals or inactivity thresholds", and "licenses are reclaimed automatically and consistently" during offboarding. The page's dashboard mock-up shows "Unused licenses / Seats ready for review / Review" and "License recovered". The page does not say how inactivity is measured — [GAT cost optimization page](https://gatlabs.com/google-workspace-cost-optimization/)
- GAT Flow's offboarding actions include:
  - **Account:** suspend or delete user, force sign-out, revoke app tokens, change password, clear recovery data, disable 2SV, delete backup codes and app passwords, change OU, hide from the directory, remove roles, clear aliases and send-as.
  - **Data:** "Google application data transfer", migrate Drive, migrate Keep, unshare owned files, remove access to files and folders.
  - **Gmail:** migrate emails, auto-reply, set or remove auto-forwarding, filters, labels, move or remove delegation.
  - **Calendar:** transfer, delete, unshare or wipe events.
  - **Groups:** remove from all groups, all except exclusions, or selected groups.
  - **Chat:** remove from Chat spaces.
  - **Devices:** wipe ChromeOS and mobile devices (Delete, Block, Remote wipe, Wipe account).
  - **Licence:** "Change google license assignment".
  - **Archive:** archive and unarchive user.
  - **Vault:** export, hold, remove from hold.
  - **Workflow control:** "Delay workflow"; run immediately after approval or on a scheduled date; "Approve workflow" as a second verification step; webhook calls.

  Source — [GAT Flow offboarding actions](https://gatlabs.com/knowledge/tech-tips/actions-available-when-offboarding-users)
- A GAT archived-users page says GAT Flow handles secure offboarding, ownership transfers, data archiving and licence management. GAT+ gives visibility across active, suspended and archived users — [GAT archived users](https://gatlabs.com/archived-users/) (from search snippet, not fetched)

**BetterCloud**
- Three modules: **User Automation** (no-code workflow builder, conditional logic, self-service agent); **Spend Optimization** (licence reclamation, apps, users and contracts in one view, usage insights, contract benchmarking); **Workspace Management for Google** (Google lifecycle automation, bulk user updates, signature enforcement, Shared Drive and My Drive security). Its FAQ claims 100+ integrations and mentions ITSM — [BetterCloud pricing](https://www.bettercloud.com/pricing)
- BetterCloud's "Archive User" workflow action assigns the Google Archived User licence. Triggers: an HRIS departure event (Workday, BambooHR, Rippling named), removal from an active-employee group or OU, or a manual run. Recommended order: transfer Drive to the manager, forward email to the manager or a shared inbox, remove from distribution lists and shared drives, revoke third-party app access, Archive User, remove from Groups, optionally delete after retention. Pitfall named: permanently deleting the user releases the AU licence and deletes Vault data unless a hold exists — [BetterCloud blog, 2026-05-19](https://www.bettercloud.com/monitor/automatically-assign-an-archived-user-license/)
- Ownership is unclear in 2026. One German review says CoreStack took over BetterCloud in March 2026; another page says "Infotech" acquired it in 2026. Neither was verified — [search summary citing ki-syndikat.de](https://www.ki-syndikat.de/tools/bettercloud/), [hackceleration](https://hackceleration.com/labs/alternatives/bettercloud-alternatives)

**CloudM (Automate & Protect)**
- Tiers: Essential (1 offboarding workflow), Pro (3) and Enterprise (unlimited). "Archive leavers", signatures and audit logs are in every tier. There are over 30 offboarding actions, and "an initial approval step is required at the start of a workflow". Audit logs record the timestamp, author and outcome of each action and export to CSV or Sheets. The pricing page does not mention inactive-user detection, onboarding, HRIS or Slack — [CloudM pricing](https://www.cloudm.io/pricing)
- CloudM sells its own archive as cheaper than keeping a full licence or buying Google's Archived User licence. A CloudM blog puts the AU licence at about $60/user/year; that figure may be dated — [CloudM pricing](https://www.cloudm.io/pricing), [CloudM blog on AU costs](https://cloudm.io/counting-recurring-costs-au-licenses) (from search snippet)
- A CloudM solution page targets "freelancer offboarding and license archival" — [CloudM solution](https://cloudm.io/solution/automate-freelancer-offboarding-and-license-archival-with-cloudm) (title only)

**Patronum**
- Patronum ($8/user/yr): onboarding and offboarding, signatures, Drive management, contact sharing, org chart. Patronum+ ($16/user/yr) adds file-sharing governance and file expiry. Backup add-on: $3/user/month. The pricing page does not list licence management or inactive users — [Patronum pricing](https://patronum.io/pricing-for-business)
- A third-party summary says Patronum offboarding wipes mobile devices, revokes access, resets passwords, deletes calendar events, and transfers contacts, Drive and files — [Capterra/aggregator summary via search](https://www.capterra.com/p/246570/Patronum/)
- Patronum requires a licence for every active Workspace user in the domain — [Patronum help (search snippet)](https://help.patronum.io/en/category/miscellaneous-rank9f/)

**gPanel (Promevo)**
- Starter ($15/user/yr): Drive Sweep, top 12 reports, 90 days of audit logs. Standard ($30/user/yr): decommissioning, automation, bulk actions, 70+ reports, full audit history. Enterprise (contact sales): adds the API (HRIS and IdP hook-ups). Scheduled reports are mentioned. Inactive-user detection and licence management are not mentioned. The page shows "Schedule a Demo" and no free trial — [Promevo gPanel](https://www.promevo.com/gpanel)
- Promevo says the gPanel API connects to HRIS and IdP systems such as Workday or Okta to automate offboarding — [search summary of Promevo pages](https://promevo.com/blog/gpanel-pricing-2024)

**Florbs**
- Marketplace app "Automate offboarding & archiving to GCS by Florbs": custom on- and offboarding workflows, CSV- or workflow-triggered data migration, retention of suspended users' data in Google Cloud Storage or a central Workspace account, wait-N-days steps, removal from MDM and groups, and Drive sharing reports with bulk unshare. It lists 9K+ installs and a free trial. The listing was last updated 2023-01-06 and does not mention licences or inactive users — [Florbs Marketplace listing](https://workspace.google.com/marketplace/app/florbs_google_workspace_management/581064231641)
- Pricing is on request — [Software Advice](https://www.softwareadvice.com/email-signature/florbs-profile)

**Zluri**
- Flags "abandoned or unused" licences from usage tracking and deprovisions apps for leavers from one dashboard — [Zluri blog](https://zluri.com/blog/how-to-optimize-google-workspace-licenses)
- Its Google Workspace catalog lists "Usage-based license optimization" — [Zluri catalog](https://zluri.com/catalog/google-workspace)
- Zluri claims implementation in "less than 60 days", which marks it as an enterprise rollout — [Zluri GW integration](https://www.zluri.com/integrations/google-workspace)

**Torii**
- Automatic licence reclamation "based on live usage data". Identity data is joined across IdP, HRIS, browser and apps for lifecycle workflows. Google Workspace is one of its integrations — [Torii platform](https://www.toriihq.com/torii-saas-management-platform) (search snippet)
- Torii argues that suspending a Workspace user does not cut access to downstream SaaS apps on their own session timers (vendor argument) — [Torii article](https://www.toriihq.com/articles/google-workspace-deactivation-saas-licenses)

**Zylo**
- Workflows find inactive accounts from Workspace usage data and trigger reclamation on inactivity or offboarding. Insights flag low-activity users on high-cost SKUs (a right-sizing / downgrade signal). Approvals route to app owners or department managers. A Renewal Calendar alerts on upcoming renewals. It benchmarks licence cost and forecasts needs "based on usage rather than headcount". Chargeback and Slack are not mentioned for Workspace — [Zylo blog, 2025-10-09](https://zylo.com/blog/google-workspace-license-management)
- Zylo's view of the native console: Billing → Licenses shows assigned vs available, "but not inactive users or unused Gemini seats" (vendor claim, 2025-10-09) — [Zylo blog](https://zylo.com/blog/google-workspace-license-management)

**CloudEagle**
- "Monitors user activity across Gmail, Drive, and Google Meet to find inactive accounts", with configurable inactivity thresholds. It offers automated harvesting (reclaim or downgrade), automatic deprovisioning of leavers, and AI extraction of renewal dates, notice periods and auto-renew clauses from contracts, with renewal alerts. HRIS and Slack are not mentioned on this page — [CloudEagle blog, 2025-01-22](https://www.cloudeagle.ai/blogs/manage-google-workspace-licenses)

**Lumos**
- Finds unused licences "via last-login signals" and automates downgrades or reclamation. Offboarding covers revoking app access, suspending, data transfer, mailbox redirect and compliance logging. It has access requests with approvers, auto-approvals and just-in-time access, with the HRIS as source of truth. It is demo-gated — [Lumos + Google Workspace](https://www.lumos.com/integrations/google-workspace), [Lumos + Gmail](https://www.lumos.com/integrations/google-mail) (search snippet)

**Spendflo**
- "Dynamic License Management": harvesting, reclamation and downgrades from app usage data, with an admin-defined inactivity cutoff "based on the last used date". It claims savings of up to 30% (marketing) — [Spendflo DLM](https://www.spendflo.com/dynamic-license-management) (search snippet)

**Josys**
- No Google-Workspace-specific feature page was found. Capterra describes the governance tier as covering "advanced onboarding and lifecycle automation" — [Capterra Josys](https://www.capterra.com/p/267411/Josys/) (search snippet)

**Productiv**
- CloudEagle, a competitor, writes that Productiv "ceased operations in early August 2026". It cites no source, so this is single-source and commercially interested — [CloudEagle, 2026-08-10](https://www.cloudeagle.ai/blogs/productiv-shutdown-why-teams-are-moving-to-cloudeagle-ai)
- An aggregator lists Productiv tiers starting at 500–1,000 employees, all "Contact Sales" — [CostBench](https://www.costbench.com/software/vendor-management/productiv/)

### Inferences
- **Standard across the Google-only admin tools:** a multi-step offboarding workflow (suspend, transfer Drive and Calendar, forward or delegate mail, remove from groups, wipe devices, change or remove the licence or archive, delay, then delete), an audit log, and some form of approval. CloudM forces an approval step; GAT has Unlock and "Approve workflow". WorkspaceRadar's per-change approval plus undo matches the approval and audit norm. It does not match the offboarding-workflow norm.
- **Standard across the multi-SaaS platforms:** HRIS-triggered deprovisioning, usage-threshold harvesting, renewal calendars and contract extraction, and approval routing to app owners. These are mostly multi-app and enterprise concerns. For a single-vendor Google SMB, the renewal date of one Workspace contract is the only piece that obviously carries over.
- **The inactivity signal is not a strong point for any of them.** Lumos and Spendflo say last-login or last-used. GAT, Zluri, Zylo and Torii say "usage" without detail. Only CloudEagle names per-app activity (Gmail, Drive, Meet), and it is an enterprise, quote-only product. This fits the existing wedge note in CLAUDE.md §5 but adds CloudEagle as a claimant.
- **Downgrade / right-size (wrong edition)** is a named feature at Zylo ("low-activity users who don't need high-cost SKUs"), Lumos, Spendflo and CloudEagle. It is a recognised category, not unique to us.
- **Chargeback per department, OU or cost centre** was not found as a Google Workspace feature in any source read. It appears to be a multi-SaaS finance feature, and none of the pages read evidence it for Workspace.
- **Slack/Teams notifications and ticketing** were not evidenced for Workspace offboarding on any page read, except BetterCloud's generic "ITSM" FAQ mention and GAT's webhook action.

### Gaps
- GAT's inactivity measure (login vs Reports activity) is not stated on the pages read.
- I could not read CloudM's offboarding actions list (support page returned HTTP 403).
- BetterCloud's current owner (CoreStack vs Infotech claims) is unverified.
- Productiv's shutdown rests on one competitor source.
- I found no source evidencing per-OU or cost-centre chargeback, Slack/Teams alerts or ticketing integrations for Google Workspace on any of these platforms. That does not prove they are absent.
- Josys, Torii and Zluri onboarding specifics for Workspace were not found.

## 2. Google-Workspace-specific licence mechanics: Archived User licences, Frontline/Enterprise handling, licence pool forecasting, automatic-licensing pitfalls

### Takeaway
Archiving is now a first-class Directory API operation (`users.update` with `archived=true`). It frees the active licence within 24 hours but leaves add-ons such as Vault and Voice assigned. Unarchiving fails if no matching licence is free. Google publishes no AU price on the help page; CloudM puts it at about $60/user/yr. Automatic licensing is set per OU and inherited, and turning it off does not remove licences already assigned. Frontline handling and licence-pool forecasting are barely documented by any vendor.

### Cited Findings
- **Archiving a user:**
  - The user cannot sign in, is hidden from the GAL, and receives no new mail or invites.
  - The active Workspace licence becomes available for reassignment within 24 hours.
  - Add-on licences (Vault, Voice) stay with the user unless removed.
  - Archived users cannot be suspended.
  - Unarchiving needs an available matching licence; otherwise it fails and the user stays archived, and a licence must then be assigned manually.
  - Archived data counts toward pooled storage.
  - Supported editions: Business Starter, Standard and Plus; Enterprise Standard and Plus; Education.
  - Purchase: in the Admin console, or via a Google sales rep or partner.
  - API: bulk archive by CSV, or Admin SDK `users.update` with the `archived` boolean.

  Source — [Google Admin Help: Archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
- AU licences for Education are included and free of charge — [Google Admin Help: Archive users in Education editions](https://support.google.com/a/answer/15739153) (search snippet)
- AU price: BetterCloud says "a fraction" of a full licence and gives no figure ([BetterCloud, 2026-05-19](https://www.bettercloud.com/monitor/automatically-assign-an-archived-user-license/)). CloudM says about $60/user/yr, possibly dated ([CloudM](https://cloudm.io/counting-recurring-costs-au-licenses), search snippet). Google's help page gives no price ([Google Admin Help](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)).
- Ordering pitfall: inserting the Archived User SKU while the user still holds another active SKU may fail, so remove active Workspace SKUs first (secondary guide) — [xfanatical](https://xfanatical.com/blog/google-workspace-archive-user/) (search snippet)
- **Automatic licensing:**
  - It can be set for the whole organisation or per OU; child OUs inherit unless overridden.
  - Turning it off retains all licences already assigned.
  - Licences assigned after turning it off at the top level can take up to 24 hours to take effect.
  - With it off for everything, every licence must be assigned manually.

  Source — [Google Admin Help: About automatic licensing for OUs](https://knowledge.workspace.google.com/admin/billing/about-automatic-licensing-for-organizational-units), [Assign, remove, and reassign licenses](https://knowledge.workspace.google.com/admin/billing/assign-remove-and-reassign-licenses)
- Google recommends turning off automatic Workspace licensing for Cloud Identity Free users so they do not consume paid licences — [Google Cloud Identity docs](https://docs.cloud.google.com/identity/docs/how-to/turn-off-automatic-google-workspace-licensing-during-setup)
- Gemini add-ons no longer appear under Subscriptions for Business and Enterprise (June 2025, after Gemini was bundled into editions) — [Workspace Updates, 2025-06](https://workspaceupdates.googleblog.com/2025/06/update-for-gemini-add-ons-in-admin-the-console-subscriptions-page.html) (title and search snippet)
- Zylo claims to forecast licence needs "based on usage rather than headcount", which is the only licence-pool forecasting claim found — [Zylo, 2025-10-09](https://zylo.com/blog/google-workspace-license-management)
- AppSheet (not core Workspace) got a native Licenses page in July 2025. It shows purchased, assigned and used-this-month licences and warns when usage exceeds purchases. This is the pattern of a native "used vs assigned" view, but it covers AppSheet only — [Workspace Updates, 2025-07](https://workspaceupdates.googleblog.com/2025/07/appsheet-license-management-updates.html)

### Inferences
- Unarchive can fail when no matching licence is free, and add-ons stay attached on archive. Both are cheap, valuable checks: "archived user still holds a Vault or Voice add-on" and "you have no free seat to unarchive X". They need only the licensing scope and Directory read.
- An AU-vs-full-licence cost comparison needs an AU price. Google publishes none, so it would have to be admin-declared (an `ADMIN_DECLARED` provenance tag).
- Automatic licensing is per OU and inherited, which is why a released seat can be silently re-consumed. The project already records this as ruling 92. No vendor page read makes it a named feature, so a pre-release warning such as "auto-licensing is ON for this OU" would be a small differentiator. Note that the setting is read from the Admin console Billing page; no API for it was found in this research (gap).

### Gaps
- No source found on how any vendor handles **Frontline** or **Enterprise** SKUs (e.g. Frontline Starter/Standard eligibility or mixed-edition pools). Google's help page did not list Frontline among the AU-supported editions.
- No API to read the automatic-licensing setting was found.
- No authoritative current AU price.
- Licence-pool forecasting is evidenced only as a one-line Zylo claim.

## 3. Pricing, minimums, free tiers and demo-gating

### Takeaway
The Google-only admin tools charge about $8–34 per user per **year**, billed on **all active users** in the domain, with no free tier except BetterCloud's $0 Spend Optimization Basic. The multi-SaaS platforms are almost all quote-only and demo-gated, with reported entry points in the thousands per year. Nobody found offers a free, ungated savings number.

### Cited Findings
- **GAT Labs:**
  - The subscription must cover all active users (idle, inactive, service and suspended accounts excluded), with about 10% growth allowed free — [search snippet of GAT pricing](https://gatlabs.com/pricing/)
  - "Cannot be limited to admin accounts only"; billed in USD for US/CA and in EUR elsewhere — [GAT pricing](https://gatlabs.com/pricing/)
  - A pricing change took effect on 2025-07-01, details not found — [GAT pricing updates](https://gatlabs.com/pricing-updates/) (title only)
  - Reported figures conflict: a Secure plan at €/$34/user/yr (GAT page snippet), "from €16/yr" (Krowdbase), $14–30 (TrustRadius) — [Krowdbase](https://www.krowdbase.com/software/gat-labs), [TrustRadius](https://tr-web.dev.trustradius.com/products/gat-labs/pricing)
  - Trials cover GAT+ and Shield; Unlock and Flow are not available in trials (snippet) — [GAT pricing](https://gatlabs.com/pricing/)
- **Patronum:** $8/user/yr (Patronum), $16/user/yr (Patronum+), backup $3/user/month. A licence is needed for every active user. Charities get 75% off Patronum+ ($4) — [Patronum pricing](https://patronum.io/pricing-for-business), [Patronum help](https://help.patronum.io/en/category/miscellaneous-rank9f/) (snippet)
- **gPanel:** Starter $15/user/yr, Standard $30/user/yr, Enterprise contact sales; demo CTA, no trial shown on the page — [Promevo gPanel](https://www.promevo.com/gpanel). A 14-day Starter trial is claimed by a third party — [itechguides](https://www.itechguides.com/products/gpanel/)
- **CloudM Automate & Protect:** Essential $1.50/user/month, Pro $3.00, Enterprise custom. Billed annually; no minimum stated; "Get a quote" CTA. Business Continuity starts at $1/user/month and is designed for 250+ users — [CloudM pricing](https://www.cloudm.io/pricing)
- **BetterCloud:** module pricing by quote. **Spend Optimization Basic at $0/month** (licence utilisation and contract management); a Spend Optimization trial; first BetterRenewal contract free. The $0 tier and trials sign up without a demo — [BetterCloud pricing](https://www.bettercloud.com/pricing). A UK G-Cloud listing shows £3/user/month (possibly dated) — [G-Cloud](https://www.applytosupply.digitalmarketplace.service.gov.uk/g-cloud/services/851789907882287)
- **Florbs:** price on request; free trial on the Marketplace — [Software Advice](https://www.softwareadvice.com/email-signature/florbs-profile), [Marketplace](https://workspace.google.com/marketplace/app/florbs_google_workspace_management/581064231641)
- **Zluri:** not published. TechRadar indicates about $4–8/user/month, custom for enterprise — [TechRadar](https://techradar.com/pro/zluri-review), [Software Advice](https://www.softwareadvice.com/saas-management/zluri-profile/)
- **Torii:** quote-based; third-party figures conflict ("from $2.50/employee/month" on Fitgap; an editorial estimate of "$149/mo") — [Fitgap](https://us.fitgap.com/products/torii), [itechguides](https://www.itechguides.com/products/torii/), [Toolradar](https://toolradar.com/tools/torii-saas)
- **Josys:** Discovery tier $100/month; governance tier not disclosed; Capterra shows $19/user/month and ¥680 in places (possibly legacy) — [PricingSaaS](https://pricingsaas.com/companies/josys), [Capterra](https://www.capterra.com/p/267411/Josys/)
- **Spendflo:** quote-based; a third party puts the entry point at about $18,000/yr (unverified) — [Sonary](https://sonary.com/reviews/spendflo/)
- **Lumos, Zylo, CloudEagle, Productiv:** no published pricing on the pages read. Lumos is behind a "Get a Demo" CTA — [Lumos](https://www.lumos.com/integrations/google-workspace), [CostBench on Productiv](https://www.costbench.com/software/vendor-management/productiv/)

### Inferences
- Per user per year, the Google-only tools cost about $8 (Patronum) to $36 (CloudM Pro), billed on every active user. For a 50-user SMB that is roughly $400–1,800/yr. WorkspaceRadar's flat €5/15 per month (€60–180/yr) is far cheaper at any SMB size, so pricing is a real wedge to keep.
- "Billed on all active users" is the norm at GAT and Patronum. A flat price not tied to headcount is a differentiator worth stating on the landing page.
- BetterCloud's $0 Spend Optimization Basic is the only free licence-utilisation tier found. It is the closest competitor to "the savings number is free", but it is a multi-SaaS sign-up product, not a Marketplace one-click install.

### Gaps
- GAT's current per-plan prices after 2025-07-01 are not confirmed (the page content was truncated).
- No vendor states a minimum seat count, except CloudM Business Continuity (250+) and Productiv's reported 500+ tiers.
- Zylo, CloudEagle and Lumos prices were not found.

## 4. What Google's Admin console now does natively (2025–2026), and whether it eats this niche

### Takeaway
Google has invested heavily in **Gemini** usage reporting: Org and User-level reports, usage levels including "Zero", days at limit, and an "Upgrade users" button. In 2026 it also added an advisory-only Gemini side panel for super admins (Business editions) and inbound SCIM for HRIS-driven lifecycle. I found no native "inactive licence", "licence savings" or "licence recommendation" feature in the 2025–2026 release notes I read. The native licensing views show assigned vs available, and native per-user activity sits in User reports, which have no cost join. Google's own monetised recommendation direction is **upsell** (upgrade at-limit users to AI Expanded Access), not reclaim.

### Cited Findings
- **Gemini reports, Org-level** (Admin console > Generative AI > Gemini reports): active Gemini users and their share of licensed users, eligible licences, users at their AI limit, daily usage, adoption per app and feature, filterable by OU, group and 7/28/90 days, with Download — [Google Admin Help: Review Gemini usage](https://knowledge.workspace.google.com/admin/generative-ai/review-gemini-usage-in-your-organization)
- **Gemini reports, User-level** (past 28 days): days at limit, overall usage level (High = top 10% of non-zero users with 20+ uses; Medium = 5+ uses; Low = 4 or fewer; **Zero = no usage**), active days, usage level per app, and CSV export. An "Upgrade users" action moves at-limit users to **AI Expanded Access**. Data lags 2–3 days — [same page](https://knowledge.workspace.google.com/admin/generative-ai/review-gemini-usage-in-your-organization)
- Gemini audit logs via the Admin SDK Reports API give active users, per-app usage and a last-used timestamp per user. The Directory "Gemini Last usage" column "may show inaccurate or incomplete data" because add-on references are being removed — [same page](https://knowledge.workspace.google.com/admin/generative-ai/review-gemini-usage-in-your-organization); [Workspace Updates, 2025-07: Gemini audit logs in Reporting API](https://workspaceupdates.googleblog.com/2025/07/gemini-audit-logs-reporting-api-audit-and-security-invesitgation-tools.html) (title)
- 2026-02-17: feature-level usage and threshold reports added. Google says the data offers "insight into when they may need to adjust their Workspace subscriptions", namely upgrades when users hit AI limits. All Workspace customers; rollout from 2026-02-16 — [Workspace Updates, 2026-02](https://workspaceupdates.googleblog.com/2026/02/view-gemini-feature-usage-and-threshold.html)
- 2026-08-17: Google Chat usage metrics added to the Gemini reports dashboard — [Workspace Updates, 2026-08](https://workspaceupdates.googleblog.com/2026/08/view-google-chat-usage-metrics-in-Gemini-reports-dashboard.html) (via the What's New listing)
- **Gemini in the Admin console** (2026-08-17): a side panel from the Google Bar on most pages and AI Overviews in the console search bar, giving guidance, best practices and step-by-step help. Examples include "auditing application usage" and "investigating configuration drift". **Business Starter, Standard and Plus only; super admins only; on by default.** The post does not say it performs actions, and does not mention licences, inactive users or cost — [Workspace Updates, 2026-08-17](https://workspaceupdates.googleblog.com/2026/08/use-gemini-to-help-manage-google-Workspace-for-your-organization.html)
- **Inbound SCIM** (2026-07-06, rollout from 2026-07-09): Google Workspace acts as a SCIM service provider, so any SCIM-capable IdP, **HRIS** or custom app can provision, update and deactivate users and groups in real time. Business and Enterprise editions; cost not stated; licence assignment not mentioned — [Workspace Updates, 2026-07](https://workspaceupdates.googleblog.com/2026/07/streamline-identity-lifecycle-management-in-Google-Workspace-with-new-inbound-SCIM-support.html)
- Other 2026 lifecycle releases: secondary calendars now follow their owner's lifecycle (2026-10-05); the AI control center for AI and agent access to Workspace data (2026-05-04); incremental exports for backups (2026-06-22) — [Google What's New](https://knowledge.workspace.google.com/admin/releases/whats-new)
- I found no 2025–2026 release on licence management, inactive users, archived users, recommendations or cost/billing in the What's New page read (first 100k characters of 114k) — [Google What's New](https://knowledge.workspace.google.com/admin/releases/whats-new)
- **Native activity reports:** User reports > Accounts shows status, 2SV enrolment and enforcement, number of external apps, storage (total, Gmail, Drive, Photos), Gmail last-used time (web, POP, IMAP), sent and received counts, Drive last active, edited, viewed and added counts, and Classroom last used. It filters by OU, group or date and exports up to 100,000 rows to Sheets or CSV. **It has no licence column**, and admin status was removed from the report — [Google Admin Help: User reports: Accounts](https://knowledge.workspace.google.com/admin/reports/user-reports-accounts)
- Last sign-in is per user on the Users page, with up to 3 days of lag — [Google Admin Help: View your users' last sign-in](https://knowledge.workspace.google.com/admin/reports/view-your-users-last-sign-in)
- A third-party blog says the Users UI "does not support advanced filtering or sorting to find these inactive users" — [xfanatical](https://xfanatical.com/blog/print-inactive-users-in-google-workspace/) (secondary, not verified)
- **Native offboarding:** delete user from Directory > Users. Super admins can transfer some data (Drive, Calendar and others) during deletion; other admins must transfer first. The user can be restored for 20 days. A user on litigation hold cannot be transferred or deleted. A failed transfer leaves the account undeleted. Google suggests suspend or archive to retain data — [Google Admin Help: Delete or remove a user](https://support.google.com/a/answer/33314) (search snippet)
- No Workspace Updates post announcing a new native offboarding flow was found — (search on workspaceupdates.googleblog.com returned only third-party guides)
- Zylo's view: native Billing → Licenses shows assigned vs available "but not inactive users or unused Gemini seats" (vendor claim, 2025-10-09) — [Zylo](https://zylo.com/blog/google-workspace-license-management)

### Inferences
- **Biggest native overlap with WorkspaceRadar: Gemini usage.** Google now ships a free per-user Gemini usage level ("Zero" included) with OU and group filters and export. A "Gemini add-on usage" finding that only lists zero-use users duplicates Google. Since Gemini is bundled into editions (add-ons removed from Subscriptions in 2025-06), the euro case for Gemini non-use is weak unless a user holds a separately billed SKU such as AI Expanded Access. The remaining value is the join to cost and to the rest of the seat's activity.
- **Google's direction is upsell, not reclaim.** Its licence-adjacent action is "Upgrade users" for at-limit users. Nothing native says "this seat is dormant, here is the euro saving, release it". The wedge (activity × SKU price × plan realisability) is still unoccupied natively as of 2026-11. **Watch item:** the Gemini side panel already offers "auditing application usage" guidance in Business editions, which are WorkspaceRadar's exact segment. A future step to "suggest unused licences" would be a small step for Google.
- Inbound SCIM lowers the value of building HRIS connectors ourselves: an SMB with BambooHR, Personio or HiBob can now drive Google's user lifecycle directly. This only holds where the HRIS supports SCIM push, which was not verified per HRIS. Offboarding tools that trigger from HRIS (BetterCloud, GAT, Lumos) lose part of their moat.
- The native Accounts report already gives per-user activity, storage and 2SV with export. "Just use the Admin console" is partly true for raw data. The defensible part is joining it to licences and price, ranking it, and running an approval workflow; the Accounts report has no licence column.

### Gaps
- The last 14% of the What's New page was not read, so a late-2026 licence-related release could be missing.
- I found no Google statement on whether the Gemini admin side panel can take actions, or on plans for licence recommendations.
- I did not verify which HRIS products (BambooHR, Personio, HiBob) support pushing to Google's new inbound SCIM.
- The Apps usage report's columns were not read.

## 5. Google API and OAuth scope needed per feature, and whether it is restricted

### Takeaway
Most offboarding steps run on **Admin SDK** scopes (Directory user, group, device, Data Transfer, licensing), which Google's Directory docs do not label as restricted. **Mail forwarding, delegation, auto-reply and filters need `gmail.settings.basic` or `gmail.settings.sharing`, which Google classifies as Restricted.** Those would trigger CASA under CLAUDE.md Rule 1.

### Cited Findings
- **Gmail scopes classified Restricted:** `mail.google.com`, `gmail.readonly`, `gmail.compose`, `gmail.insert`, `gmail.modify`, `gmail.metadata`, **`gmail.settings.basic`** ("See, edit, create, or change your email settings and filters") and **`gmail.settings.sharing`** ("Manage your sensitive mail settings, including who can manage your mail"; "restricted to administrative use only"). Sensitive: `gmail.send` and the add-on scopes. Non-sensitive: `gmail.labels` — [Gmail API scopes](https://developers.google.com/workspace/gmail/api/auth/scopes)
- **Directory API scopes:** `admin.directory.user` (all user operations, including the `archived` flag), `admin.directory.user.readonly`, `admin.directory.group` and `admin.directory.group.member` (group membership removal), `admin.directory.device.mobile.action` (mobile wipe or block), `admin.directory.device.chromeos`, `admin.directory.orgunit`, `admin.directory.rolemanagement`, `admin.directory.user.security` (app-specific passwords, OAuth tokens, backup codes: revoke tokens and 2SV clean-up). The docs give no sensitive or restricted labels and say public apps using user-data scopes must complete verification — [Directory API authorizing](https://developers.google.com/workspace/admin/directory/v1/guides/authorizing)
- **Data Transfer API:**
  - Scope: `admin.datatransfer`.
  - Calendar parameter: `RELEASE_RESOURCES`.
  - Drive-type parameter: `PRIVACY_LEVEL` SHARED/PRIVATE; both are needed to transfer all files.
  - Call `applications.list` for the current set of transferable apps.

  Source — [Data Transfer transfers.insert](https://developers.google.com/workspace/admin/data-transfer/v1/reference/transfers/insert), [Transfer parameters](https://developers.google.com/workspace/admin/data-transfer/v1/parameters)
- **Archiving:** Admin SDK `users.update` with the `archived` boolean — [Google Admin Help](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
- **Gemini last-used and usage:** Reports API (Gemini audit logs) — [Google Admin Help](https://knowledge.workspace.google.com/admin/generative-ai/review-gemini-usage-in-your-organization)
- **Reports API users usage report:** last-login timestamps, the suspended state, and a 450-day maximum window — [Reports API Users Usage](https://developers.google.com/admin-sdk/reports/v1/guides/manage-usage-users) (search snippet)

### Feature → scope map (for the report writer)

| Feature seen at competitors | API / scope | Restricted? | Source |
|---|---|---|---|
| Suspend, archive, change OU, reset password | Directory `admin.directory.user` | Not labelled restricted | [Directory scopes](https://developers.google.com/workspace/admin/directory/v1/guides/authorizing) |
| Revoke OAuth tokens, app passwords, backup codes | `admin.directory.user.security` | Not labelled restricted | same |
| Remove from all groups | `admin.directory.group.member` / `group` | Not labelled restricted | same |
| Wipe or block mobile devices | `admin.directory.device.mobile.action` | Not labelled restricted | same |
| Transfer Drive and Calendar ownership to manager | `admin.datatransfer` | Not labelled restricted | [Data Transfer](https://developers.google.com/workspace/admin/data-transfer/v1/reference/transfers/insert) |
| Release, re-assign or swap licence, assign Archived User SKU | Enterprise License Manager `apps.licensing` | Already held by WorkspaceRadar | [Archive help](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts) |
| Set mail forwarding, auto-reply, filters | `gmail.settings.basic` | **Restricted** | [Gmail scopes](https://developers.google.com/workspace/gmail/api/auth/scopes) |
| Add or remove mail delegation, send-as | `gmail.settings.sharing` | **Restricted** | same |
| Migrate emails, Vault-free mail export | `gmail.*` content scopes | **Restricted** | same |
| Unshare owned files, change file permissions | Drive API (content scope) | Not verified here (CLAUDE.md treats Drive content as restricted) | — |
| Vault export or hold | Vault API (`ediscovery`) | Not verified here | — |

### Inferences
- A WorkspaceRadar "offboarding pack" that stays inside the current budget rule is feasible with Admin SDK scopes only: suspend, transfer Drive and Calendar via Data Transfer, remove from groups, revoke tokens, wipe the mobile device, then archive or release the licence. **Forwarding and delegation are excluded**, because they need restricted Gmail settings scopes. Unless the Admin SDK has an admin-side route for these settings, which was not found here, they are a CASA budget decision under Rule 1.
- Each new write scope (`admin.datatransfer`, `admin.directory.group.member`, `admin.directory.device.mobile.action`, `admin.directory.user.security`) would likely need its own OAuth verification. The project's own history shows `admin.directory.user` was split out of review and is still unverified (CLAUDE.md, 2026-11-03), so even suspend and archive are currently blocked on verification.

### Gaps
- No Google page read states the sensitive vs restricted classification of the Admin SDK, Data Transfer, Drive, Calendar or Vault scopes. The Directory docs carry no labels. The authoritative list would be the Google Cloud OAuth consent-screen scope picker, or the "Restricted scopes" policy page, which was not fetched.
- I did not check whether the Admin SDK or the Admin console offers an admin-level mail-routing alternative to forwarding (e.g. Gmail routing rules under admin settings).

## 6. Synthesis: which features are standard, which an SMB admin would expect from us, which are enterprise-only noise, and what we can copy cheaply

### Takeaway
For an SMB Google admin, the expected baseline from this category is a **guided leaver offboarding**: suspend, transfer Drive and Calendar to the manager, remove from groups, revoke tokens and wipe devices, archive or release the licence, with a delay and approval, plus an audit log. Every Google-only competitor sells this at $8–36/user/yr. WorkspaceRadar already has the licence-release, approval, undo and evidence parts. The rest is mostly reachable with non-restricted Admin SDK scopes, except mail forwarding and delegation. Renewal tracking of the single Workspace contract is a cheap carry-over from the SaaS-management platforms. HRIS connectors, multi-app harvesting, chargeback, contract AI and access requests are enterprise noise for this buyer, and native inbound SCIM now covers part of the HRIS need.

### Cited Findings
- Offboarding breadth is the core of GAT Flow ([actions list](https://gatlabs.com/knowledge/tech-tips/actions-available-when-offboarding-users)), CloudM (30+ actions, approval required; [pricing](https://www.cloudm.io/pricing)), BetterCloud (Archive User ordering; [blog](https://www.bettercloud.com/monitor/automatically-assign-an-archived-user-license/)), Florbs (wait-N-days, groups, MDM; [Marketplace](https://workspace.google.com/marketplace/app/florbs_google_workspace_management/581064231641)) and gPanel (decommissioning in Standard; [Promevo](https://www.promevo.com/gpanel)).
- Renewal calendars and alerts are standard at Zylo ([Zylo](https://zylo.com/blog/google-workspace-license-management)) and CloudEagle ([CloudEagle](https://www.cloudeagle.ai/blogs/manage-google-workspace-licenses)), and appear in BetterCloud's free tier as "contract management" ([BetterCloud](https://www.bettercloud.com/pricing)).
- Downgrade or right-size of high-cost SKUs for low-activity users is offered by Zylo, Lumos, Spendflo and CloudEagle — [Zylo](https://zylo.com/blog/google-workspace-license-management), [Lumos](https://www.lumos.com/integrations/google-workspace), [Spendflo](https://www.spendflo.com/dynamic-license-management), [CloudEagle](https://www.cloudeagle.ai/blogs/manage-google-workspace-licenses)
- HRIS-driven lifecycle is now native through inbound SCIM — [Workspace Updates, 2026-07](https://workspaceupdates.googleblog.com/2026/07/streamline-identity-lifecycle-management-in-Google-Workspace-with-new-inbound-SCIM-support.html)
- Archive pitfalls that are cheap to check: add-ons stay assigned; unarchive fails without a free matching licence; deleting releases the AU licence and loses Vault data without a hold — [Google Admin Help](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts), [BetterCloud](https://www.bettercloud.com/monitor/automatically-assign-an-archived-user-license/)

### Inferences

**Standard in the category, and what an SMB admin is likely to expect from us:**
1. **A leaver workflow** beyond "suspended but licensed": transfer Drive and Calendar to the manager (Data Transfer API), remove from groups, revoke OAuth tokens, then archive or release. Each step is a proposal approved like today's. The admin's main pain is "did I forget a step", so a **checklist with per-step status** is the cheapest version. It can be read-only first, reporting which steps are done, using read scopes.
2. **Archive as an alternative to release**, when the admin wants to keep data. Requires the `admin.directory.user` write scope, which is unverified, so it is blocked like suspensions. The licensing side (assign the Archived User SKU) uses `apps.licensing`, which we already hold, but the AU subscription must be purchased.
3. **A delay or scheduled date** for an approved action ("release on renewal date", "delete after 30 days"), as in GAT and Florbs.
4. **An audit-log CSV export.** CloudM exports to CSV and Sheets; WorkspaceRadar's `action_evidence` already holds the data.

**Cheap to copy, high value for SMBs:**
- **Workspace renewal date and notice-period tracking** for the one contract, admin-declared, with a reminder in the weekly briefing before renewal. Fits the existing "realisable at renewal" logic.
- **Archive and auto-licensing hygiene checks** (read-only): archived user still holding Vault or Voice add-ons; auto-licensing ON for the OU of a seat about to be released; no free seat to unarchive.
- **"Wrong edition / downgrade" framed in euros**, already built. Competitors offer it only in enterprise SaaS-management tiers.
- **Gemini**: rather than duplicating Google's Zero-usage list, show cost only where a separately billed AI SKU exists, and point to Google's native report for the rest.

**Enterprise-only noise for this buyer:** HRIS connectors (now partly native via SCIM), multi-SaaS discovery and harvesting, contract AI extraction, access-request portals with JIT, chargeback by cost centre, Slack/Teams and ticketing integrations, Vault workflows, Classroom and Chat-space actions, and multi-party approval for routine changes (GAT Unlock).

**Avoid, or treat as a budget decision:** mail forwarding, delegation, auto-reply, filters and email migration need restricted Gmail scopes ([Gmail scopes](https://developers.google.com/workspace/gmail/api/auth/scopes)).

**Strategic watch:** Google's free Gemini reports and the Business-only Gemini admin side panel. If Google adds "unused licences" to either, the free savings number loses novelty. Activity per SKU, the euro price, plan realisability and approval-gated execution would remain.

### Gaps
- No vendor-neutral data was found on which offboarding steps SMB admins actually use most.
- Chargeback, Slack/Teams and ticketing were not evidenced for Workspace at any vendor. Absence is not confirmed.
- Frontline and Enterprise SKU handling is not covered by any source read.
