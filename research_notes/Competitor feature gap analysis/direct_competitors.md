# Direct competitors of WorkspaceRadar: feature-by-feature profiles (as of 2026-11-19)

Research date: 2026-11-19. Builds on `research_notes/Google Workspace admin pain points/competitors_reviews.md` (2026-11-05) and does not repeat it.

How each item was seen:
- **[D]** = page read directly on 2026-11-19 (Marketplace listing HTML fetched with curl, or the vendor page).
- **[M]** = Marketplace review text taken from the review data embedded in the listing HTML, quoted verbatim. Dates come from the embedded timestamps (UTC). Each listing embeds at most about 10 reviews, so this is a sample.
- **[S]** = search-result summary only; not opened.
- Marketplace "permissions" lists are the consent-screen strings Google shows on the listing. Scope names in brackets (for example `apps.licensing`) are my mapping of those strings, not shown by Google.
- Reddit was not read, as instructed. G2 and Capterra block direct fetching (Cloudflare 403 again on 2026-11-19), so nothing from them here is newer than the 2026-11-05 notes.

## Which direct competitors are live, and what has changed since September 2026?

### Takeaway
All five named competitors are still live. Four of them have not changed their listings since early 2026. The real change is new entrants. Since mid-2026 at least three new Marketplace apps sell licence clean-up as part of a broader admin tool: **Gladmin** (F6S, "AI admin", free, approval before acting), **MOZAYK Workspace** (EU, €290/year, removes licences from suspended or inactive users, checks storage, estimates savings from your own prices) and **GW Cadet**. Two "inactive user" tools found in search are dead: HiView's "User Detector" page returns 404 and SeatSweep's Vercel deployment is gone.

### Cited Findings

**Named competitors, status**
- **G License Manager**: live. Listing still "updated January 20, 2026", 1M+ installs, 5 stars, "Free of charge", developer Goldy Arora, "Non-trader". The description is unchanged: the "cost saving opportunities" module still lists only three recommendations: suspended but not archived, created 30+ days ago and never logged in, and not logged in for 30+ days. There is still no price, no currency and no activity data — [G License Manager listing](https://workspace.google.com/marketplace/app/g_license_manager/315466259547) [D]
- The developer's product page `goldyarora.com/license-manager/` now returns "Page Not Found" — [goldyarora.com/license-manager](https://www.goldyarora.com/license-manager/) [D]. The listing still links to goldyarora.com for support.
- Two newer Sheets add-ons now market themselves against Goldy Arora's other tool: SheetOps calls itself "The Modern, No-Code Alternative to GAM and OK Goldy" — [SheetOps listing](https://workspace.google.com/marketplace/app/sheetops/41642477312) [D]. AdminSheet Pro calls itself "the secure, low-cost GAM & OK Goldy alternative", and a 2026-05-14 review says "Perfect replacement of OkGoldy" — [AdminSheet Pro listing](https://workspace.google.com/marketplace/app/adminsheet_pro/888820086604) [D][M]. I found no evidence that OK Goldy has been discontinued — [web search](https://slashdot.org/software/p/Ok-Goldy/) [S]
- **Workspace Audit (AppsEDU)**: live. The listing is unchanged since the 2026-11-05 check: "updated January 8, 2026", 5 stars, 33 ratings, 37K+ installs, "Free of charge with paid features" — [Workspace Audit listing](https://workspace.google.com/marketplace/app/workspace_audit_by_appsedu/837561032142) [D]. The CLAUDE.md figure of "35,000+ seats and still 33 ratings" (2026-09-23) has moved only to 37K+.
- **Inactive User Inventory (New Visions Cloudlab)**: live but apparently unmaintained. 3.8 stars from 11 ratings, 1M+ installs, pricing "Not available", no "listing updated" date shown, and support still points to a plus.google.com community (Google+ closed in 2019) — [inactiveUserInventory listing](https://workspace.google.com/marketplace/app/inactiveuserinventory/718809722883) [D]
- **Reach Seats**: live, and has changed. It now sells itself as cross-SaaS: "Microsoft 365, Google Workspace, GitHub, Slack, Zoom, and Jira are live today", with Freshservice, Zendesk, Figma and Notion "coming soon". It still flags "seats inactive for 30+ days using last-login telemetry". "License management" (deactivate or reassign) is still marked "Soon", while the FAQ still says it "is entirely read-only and always will be". The page still says "Launch pricing — ends June 30, 2026" and "Prices increase after June 30, 2026" (stale by about five months), and `reachseats.com/pricing` returns 404 — [Reach Seats](https://reachseats.com/) [D], [reachseats.com/pricing](https://reachseats.com/pricing) [D]
- **SysCloud**: the help articles are unchanged from 2026-11-05. It detects dormant or suspended users "by analyzing login and app usage activity" and recommends "Monitor", "Move to Gmail-Only license" or "Move to Archived User license", with the potential savings. It makes no change itself: "After reviewing the suggestions, you can go to the Google Admin console and change the user's license status". The article opens with Google Workspace for **Education** licence changes, so the feature appears aimed at K-12 and higher ed — [SysCloud cost help](https://help.syscloud.com/how-to-optimize-google-workspace-license-cost-with-syscloud) [D], [SysCloud determination help](https://help.syscloud.com/how-does-google-workspace-license-optimization-add-on-determine-which-paid-google-workspace-users-are-inactive-and-should-be-converted-to-archived-or-gmail-only) [D]

**New or newly noticed Marketplace apps** (found through Marketplace searches for "license", "license management", "unused licenses", "inactive users", "offboarding" and "admin audit" on 2026-11-19 — [Marketplace search "unused licenses"](https://workspace.google.com/marketplace/search/unused%20licenses) [D])
- The "unused licenses" search returns only four apps: Gladmin, MonitorWorkspace, PrivacyHawk Enterprise and SheetOps — [Marketplace search](https://workspace.google.com/marketplace/search/unused%20licenses) [D]. WorkspaceRadar's own listing shows up under "admin audit" — [Marketplace search "admin audit"](https://workspace.google.com/marketplace/search/admin%20audit) [D]
- **Gladmin** (F6S Network Global Limited): listing updated June 25, 2026; no reviews; 32 installs. "Your AI admin for Google Workspace™. Just ask it to handle almost any admin task - offboard users, make bulk changes, manage groups, clean up unused licenses, and more - or use the dashboard. Free." — [Gladmin listing](https://workspace.google.com/marketplace/app/gladmin/524713351037) [D]
- **MOZAYK Workspace** (MOZAYK, EU-hosted, French site): listing updated November 2, 2026; no reviews; 4 installs — [MOZAYK listing](https://workspace.google.com/marketplace/app/mozayk_workspace/134120895719) [D], [mozayk-workspace.com](https://mozayk-workspace.com/) [D]
- **GW Cadet** (WolfLoop Technology, Nova Scotia): listing updated October 30, 2026; no reviews; 3 installs — [GW Cadet listing](https://workspace.google.com/marketplace/app/gw_cadet/72688054574) [D]
- **SheetOps** (SyncWithTech): listing updated October 18, 2026; 5 stars from 1 rating; 174K+ installs — [SheetOps listing](https://workspace.google.com/marketplace/app/sheetops/41642477312) [D]
- **AdminSheet Pro** (HWS Technologies): listing updated May 13, 2026; 4.9 stars from 12 ratings; 226K+ installs — [AdminSheet Pro listing](https://workspace.google.com/marketplace/app/adminsheet_pro/888820086604) [D]
- **DoiT AdminPulse for Workspace**: listing updated August 21, 2026; 5 stars from 3 ratings; 23K+ installs; free — [DoiT AdminPulse listing](https://workspace.google.com/marketplace/app/doit_adminpulse_for_workspace/639424393187) [D]
- **ShiftControl** (Shift Control Pte. Ltd.): listing updated October 9, 2026; no reviews; 2K+ installs — [ShiftControl listing](https://workspace.google.com/marketplace/app/shiftcontrol/227648260921) [D]
- **AccessReview for Google Workspace** (NovaByte Lab): listing updated October 30, 2026; no reviews; "No users" — [AccessReview listing](https://workspace.google.com/marketplace/app/accessreview_for_google_workspace/807381421723) [D]
- **MonitorWorkspace** (Lokentra): listing updated May 14, 2026; 5 stars from 2 ratings; 55 installs — [MonitorWorkspace listing](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533) [D]
- **Dead**: HiView Solutions' "User Detector for Google Workspace (BETA)", which a search listed as a tool for monitoring and removing inactive users, now returns "Error 404" — [HiView page](https://hiviewsolutions.com/inactive-user-detector/) [D]. SeatSweep ("catches inactive Gmail/Drive licenses" per a search summary) returns Vercel "DEPLOYMENT_NOT_FOUND" — [seatsweep.vercel.app](https://seatsweep.vercel.app/) [D]
- Older admin suites also surface on these searches but are not new: ezPanel (688K+ installs, 4.5 stars from 21 ratings, updated June 12, 2026), xFanatical Foresight (341K+, 3.7 stars from 3 ratings, updated September 22, 2025), Advanced Admin by CLOUDPILOTS (124K+, 5 stars from 8 ratings, updated July 19, 2023) and i.Admin (5K+, no reviews, updated April 8, 2026) — [ezPanel](https://workspace.google.com/marketplace/app/ezpanel/1077868250335), [xFanatical Foresight](https://workspace.google.com/marketplace/app/xfanatical_foresight/659443922444), [Advanced Admin](https://workspace.google.com/marketplace/app/advanced_admin/197429892973), [i.Admin](https://workspace.google.com/marketplace/app/iadmin/134861696396) [D]

### Inferences
- The field has moved from "report idle seats" to "do the admin work, licence clean-up included". Every 2026 entrant that touches licences (Gladmin, MOZAYK, GW Cadet, SheetOps) can also write: remove or reassign licences, suspend users and run offboarding. The only read-only ones left are Reach Seats, SysCloud's recommendations, Workspace Audit and AccessReview.
- Gladmin is the competitor closest to WorkspaceRadar's positioning ("AI admin", approval before sensitive actions, licence clean-up). It is backed by a Google partner that makes money from reselling Workspace, so it can give the agent away for free.
- MOZAYK is the closest on licence features: suspended or inactive users' licences, removal, a storage check and savings from your own prices. That is most of WorkspaceRadar's leaver check plus an admin price override. It is EU-hosted and priced in euros, the same niche. Its signal for "inactive" is not stated.
- Reach Seats' "always read-only" pledge and its "License management – Soon" item still contradict each other, as on 2026-11-05. The stale launch-pricing banner suggests the product is updated slowly.

### Gaps
- I could not confirm the current paid tiers of Workspace Audit: workspaceaudit.com renders only through JavaScript and Capterra blocked the fetch.
- I could not confirm whether OK Goldy (a separate Goldy Arora tool, not G License Manager) is still maintained.
- There is no reliable source on how many installs are active. Marketplace counts are cumulative and include failed or uninstalled installs.

## What does each competitor read, report and do?

### Takeaway
On the narrow job, three tools are near-direct: G License Manager (bulk licence operations plus a three-rule savings checklist, no money figures), SysCloud (activity-based recommendations to move users to Archived or Gmail-only licences, with savings, read-only) and MOZAYK (licence removal for suspended or inactive users, with a savings estimate). None of them shows evidence that it joins Reports activity to per-SKU euro prices, splits savings into "now" and "at renewal", or offers undo. Most competitors' extra features fall into five groups: bulk operations from a sheet, offboarding with data transfer, security configuration audits, HR and webhook integrations, and multi-tenant support for MSPs.

### Cited Findings

**G License Manager (Goldy Arora; Sheets add-on)** — [listing](https://workspace.google.com/marketplace/app/g_license_manager/315466259547) [D]
- Reads directory users and licences into a sheet. Actions: "bulk manage licenses (e.g assign licenses, update licenses, remove licenses export licenses)", for Workspace and Cloud Identity.
- Savings module: three rules with an adjustable {30}-day threshold, all based on login or suspension: suspended but not archived ("consider leveraging archiving license"), created but never logged in, not logged in for 30+ days. There is no price and no currency.
- Scopes, from the consent strings: all Sheets (edit/delete), "View and manage the provisioning of users" (`admin.directory.user`, write), "View and manage Google Workspace licenses" (`apps.licensing`), email and profile. No Reports scope.
- No alerts, scheduling, history, integrations or multi-domain support are described.

**Workspace Audit by AppsEDU** — [listing](https://workspace.google.com/marketplace/app/workspace_audit_by_appsedu/837561032142) [D]
- Reads security settings ("100+ best-practice security settings") across Gmail, Drive, Calendar and Meet, third-party OAuth apps per user, Shared Drives with zero managers, Groups that are "Public on the Internet" or allow external members, files shared with personal Gmail accounts, admin roles, Super Admin 2SV enforcement, and "Zombie Accounts" (inactive >90 days, "to save on license costs").
- Reports: a "Compliance Score"; a daily "Security Timeline" of setting changes and regressions; PDF and CSV exports; a "Fix It" link that opens the exact Admin console page. A 2026-04-30 review also mentions "Accept risks" — [listing](https://workspace.google.com/marketplace/app/workspace_audit_by_appsedu/837561032142) [M]
- Actions: none in Google ("Strictly Read-Only"); fixes are made in the Admin console through the deep link. The listing says users can "revoke risky apps immediately", which conflicts with read-only unless that also means a console link.
- Scopes shown: Cloud Identity policies (`cloud-identity.policies.readonly`), org units, groups, email and profile. No user, Reports, licensing, Drive or Gmail scope is shown. The listed Drive-sharing, third-party-app and inactivity features would need more than this, so the listing is either incomplete or some features use other access. I did not resolve this.
- Free "Core 10" health check; paid features not priced on the listing.

**Inactive User Inventory (New Visions Cloudlab; Sheets add-on, K-12)** — [listing](https://workspace.google.com/marketplace/app/inactiveuserinventory/718809722883) [D]
- Features: "ability to set the threshold number of days that defines user inactivity" and to "scan only particular Organizational Units". Framed for school pastoral use (students who lost credentials, have no home internet or have left), not cost.
- Scopes: "See, edit, create, and delete all of your Google Drive files" (full Drive, a restricted scope), Sheets, org units (manage), "View and manage the provisioning of users", user info, external service.

**Reach Seats** — [reachseats.com](https://reachseats.com/) [D]
- Reads users, licence assignments and last-login data from six providers through OAuth; a daily sync at "2 AM UTC" plus a manual sync.
- Reports: zombie seats (30+ days since last login), "Monthly waste per seat and platform", filtering by platform, sorting by days inactive or wasted spend, a CSV export, and "Every flagged seat shows exactly why it was marked inactive".
- Admin and viewer roles; AES-256-GCM token encryption; database "hosted in the EU"; multi-tenant with separate organisations.
- Actions: none today; "License management – Soon" (deactivate or reassign).
- No email alerts, Slack or HR integration, or MSP mode is described.

**SysCloud (licence optimisation inside its backup and security suite)** — [SysCloud cost help](https://help.syscloud.com/how-to-optimize-google-workspace-license-cost-with-syscloud), [SysCloud determination help](https://help.syscloud.com/how-does-google-workspace-license-optimization-add-on-determine-which-paid-google-workspace-users-are-inactive-and-should-be-converted-to-archived-or-gmail-only) [D]
- Signals: "login activity" plus "app usage activity". Recommendations: Monitor / Move to Gmail-only / Move to Archived User, depending on how long the user has been inactive and whether they are suspended. Shows the cost effect of moving users to cheaper or free licence types.
- Actions: none; the admin changes licences in the Admin console.
- Price and scopes for this feature are not stated in the help pages. SysCloud's main product is backup (Google Workspace, Classroom, Admin Console, Microsoft 365, Entra, QuickBooks), so as a backup product it likely holds wide content access. That is an inference, not checked.

**Gladmin (F6S)** — [listing](https://workspace.google.com/marketplace/app/gladmin/524713351037), [gladmin.ai](https://gladmin.ai/) [D]
- Two interfaces: a natural-language chat ("offboard Jordan and move their files to Juana") and a dashboard. "confirming anything sensitive and asking for approval before it acts".
- Users: create, update, suspend, archive, restore, delete; "Complete offboarding — suspend an account, transfer Drive™ files to a colleague and then delete"; password resets; OU moves; aliases; restore deleted users within Google's recovery window; directory audit by OU, admin status, last login and suspended state.
- Groups: create, rename, delete, members and roles in bulk, group settings, aliases.
- Devices: inventory with filters by model, ownership, OS, patch level and last sync; remote wipe.
- Licences: "Assign and revoke licenses by user individually, in bulk and with built-in validation", across Workspace, Cloud Identity, Vault, Chrome, Voice, Gemini, AppSheet and more. The pricing page lists "Optimize subscriptions", "Find unused licenses", "Cost explorer", "Identify security improvements" and "Implement security updates".
- Automation: "Real-time and scheduled directory and device sync"; "Offboarding completes automatically". Guidance on SPF, DKIM, DMARC, SSO, retention and admin roles.
- Access: needs a super admin and domain-wide delegation. The Marketplace permission list shows only email and profile. My inference is that the domain-wide delegation scopes are granted separately and not shown there.
- How it finds "unused licenses" is not described anywhere I read.

**MOZAYK Workspace** — [listing](https://workspace.google.com/marketplace/app/mozayk_workspace/134120895719), [mozayk-workspace.com](https://mozayk-workspace.com/) [D]
- Licences (translated from the French site): "Identify licences assigned to suspended or inactive accounts, including Google Voice licences. Remove unnecessary licences, check the available storage and estimate possible savings from your own prices."
- Lifecycle: onboarding and offboarding; scheduled suspension or deletion of a leaver; Drive and Calendar transfers; role templates (OU, groups, licences, shared drives, calendars); HR integrations with Lucca, PayFit and BambooHR; webhooks for n8n, Make and Zapier; "Each operation subject to approval stays under your control before it runs".
- Security: accounts without 2SV, inactive users, privileged admins, external and public Drive sharing, third-party apps and OAuth review (revoke after validation), SPF/DKIM/DMARC/MX checks, alerts on unusual downloads, incident tracking.
- Other: Drive folder templates, meeting-room booking clean-up, a time-stamped log of actions taken in the tool, per-member roles, an MSP plan ("Prestataire", multiple organisations from one account).
- Scopes: "See and download all your Google Drive files" and "See, edit, create, and delete all of your Google Drive files" (restricted), full Calendar, user provisioning (write), groups (write), licences, Reports usage and audit, data transfers, mobile and ChromeOS devices (manage).

**GW Cadet (WolfLoop)** — [listing](https://workspace.google.com/marketplace/app/gw_cadet/72688054574) [D]
- A sheet-based bulk console: list users, groups, OUs, ChromeOS devices, rooms, licences and audit activity, choose an action per row, preview, confirm, and get a result per row ("green when it worked, blue when it was already done, red with a plain-language reason when it failed").
- Licences: "see who holds which Google license, then assign, change or remove licenses in bulk".
- Scopes: only "spreadsheets that this application has been installed in" (not all Sheets), user, group and OU provisioning (write), licences, audit reports (read), ChromeOS, calendar resources. No Drive or Gmail.

**SheetOps (SyncWithTech)** — [listing](https://workspace.google.com/marketplace/app/sheetops/41642477312) [D]
- Single-sheet bulk CRUD for users (create, suspend, archive, restore, delete), groups, OUs, ChromeOS devices and licences ("Audit, assign, reassign, or revoke ... licenses ... in bulk"); an "Apply Changes" tickbox with installable triggers.
- **Multi-client mode for MSPs and resellers**: one partner service account with domain-wide delegation, each client's super admin authorises once, a "Test Connection" check, and rows from several client domains in one sheet.
- Scopes: the installed sheet only, user, group, OU, schema and ChromeOS provisioning (write), licences. No Reports, Drive or Gmail.

**AdminSheet Pro (HWS Technologies)** — [listing](https://workspace.google.com/marketplace/app/adminsheet_pro/888820086604) [D]
- Bulk users, groups and aliases; "Deleted User Recovery" within the 20-day window; pacing that avoids Apps Script quota errors; live progress bars. No licence feature is listed. Free for the first 100 operations.

**DoiT AdminPulse for Workspace (free Sheets add-on)** — [listing](https://workspace.google.com/marketplace/app/doit_adminpulse_for_workspace/639424393187) [D]
- A security checklist with Admin console shortcuts; an inventory of settings through the Cloud Identity Policy API, with OU and group differences; users' last sign-in, admin status and 2SV; MX, SPF, DKIM and DMARC queries; group misconfiguration (anyone can email, no moderation); all aliases; mobile devices; "optimize license allocation"; shared drive settings; OAuth tokens and connected apps with their scopes; user-generated app passwords.
- Scopes include full Drive, Sheets, "Send email as you", licences, Cloud Identity policies, mobile device metadata, groups settings and "run when you are not present".

**MonitorWorkspace (Lokentra)** — [listing](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533), [pricing](https://www.monitorworkspace.com/pricing) [D]
- User directory with last login, 2SV, storage, licences and account health; read-only Gmail content viewing for investigations; an Email Transfer of a leaver's inbox; Google Chat export to Cloud Storage; security events (suspicious logins, OAuth grants, privilege changes, 2FA resets); group health scoring; "Identify unused seat assignments and role drift"; an audit log of actions in the tool.
- Says it is "CASA Tier 2 assessed (TAC Security, April 2026)".
- Needs domain-wide delegation and "A Google Cloud™ project ... to host the connector service account (setup guide provided)".
- Scopes include Gmail message read, labels, insert, settings and sensitive settings (restricted), Chat messages, "Manage users", licences and usage reports.

**ShiftControl** — [listing](https://workspace.google.com/marketplace/app/shiftcontrol/227648260921) [D]
- Provisioning and deprovisioning across Workspace and connected SaaS apps; dynamic groups driven by HR attributes; "See every SaaS app, license, and group membership in one place. Surface unused seats, redundant tools"; incident response (suspend, revoke sessions).
- Scopes include audit reports, user, group, OU, alias and role management, licences and data transfers.

**AccessReview (NovaByte Lab)** — [listing](https://workspace.google.com/marketplace/app/accessreview_for_google_workspace/807381421723) [D]
- Quarterly manager-led access reviews (Keep / Change / Remove) through one personal link per manager, with reminders; flags admins without 2SV, external members of internal groups, accounts with no sign-in for 90+ days and accounts with no manager.
- CSV and HTML evidence reports "chained with HMAC-SHA256 hashes".

### Inferences
- **Activity versus login.** Only SysCloud (and possibly MonitorWorkspace, which holds the usage-reports scope) claims to use app usage rather than login. G License Manager, Reach Seats, Workspace Audit, AccessReview and Inactive User Inventory use login or a days threshold. Gladmin and MOZAYK do not say. WorkspaceRadar's activity-based signal still looks distinct, with SysCloud the stated exception, as already flagged in CLAUDE.md §5.
- **Money figures.** Reach Seats (monthly waste in dollars, method unknown), SysCloud (potential savings) and MOZAYK (from the admin's own prices) show money. Only WorkspaceRadar appears to ship a per-SKU list-price table, and none shows "now" versus "at renewal".
- **Approve with undo.** Gladmin, MOZAYK and GW Cadet all confirm before acting. GW Cadet writes a per-row result and marks already-done changes. None mentions an undo of a licence release.

### Gaps
- I did not install any competitor, so features are vendor claims, not verified behaviour.
- Workspace Audit's permission list does not cover its listed features. Not resolved.
- How Gladmin and MOZAYK decide a licence is "unused" or "inactive" is undocumented in what I read.

## How are they priced, and how fast does a user reach value?

### Takeaway
Two pricing models are now common: free (G License Manager, DoiT, Gladmin, at least for now) and flat per-domain fees between about €290 and $600 a year (MOZAYK, GW Cadet, Reach Seats). WorkspaceRadar at €60 to €180 a year undercuts every paid near-competitor I could price, while Gladmin's free agent undercuts everyone. The fastest-to-value tools are OAuth self-serve web apps (Reach Seats: "<5 min to first insight"). The slowest need a Google Cloud project and domain-wide delegation (MonitorWorkspace), or are Sheets add-ons that stop when the window closes (ezPanel).

### Cited Findings
| Product | Price (as shown 2026-11-19) | Free tier / trial | Gating | Source |
|---|---|---|---|---|
| G License Manager | Free | Free | None; Sheets add-on install | [listing](https://workspace.google.com/marketplace/app/g_license_manager/315466259547) [D] |
| Workspace Audit | Free "Core 10" health check; paid not shown on listing. Capterra: from US$950 flat rate; G2: education tiers $950 / $1,450 / $2,450 (dates unknown) | Free Core 10 | Paid tiers unclear | [listing](https://workspace.google.com/marketplace/app/workspace_audit_by_appsedu/837561032142) [D]; [Capterra UK](https://www.capterra.co.uk/software/1084270/Workspace-Audit) [S]; [G2 pricing](https://www.g2.com/products/workspace-audit/pricing) [S] |
| Inactive User Inventory | "Not available" (free in practice, by inference) | — | — | [listing](https://workspace.google.com/marketplace/app/inactiveuserinventory/718809722883) [D] |
| Reach Seats | Starter $49/mo ($39 annual), 100 users, 2 integrations; Growth $99 ($79), 500 users, unlimited integrations, 5 org members; Scale $249 ($199). Shown as launch prices that "end June 30, 2026" | 7-day trial, "No credit card required" | Sign-in by Google, Microsoft or magic link, then OAuth per provider | [Reach Seats](https://reachseats.com/) [D] |
| SysCloud | Not stated for the licence feature | Unknown | Unknown | [SysCloud help](https://help.syscloud.com/how-to-optimize-google-workspace-license-cost-with-syscloud) [D] |
| Gladmin | Listing: "Free of charge"; "No seat limits and no credit card". Site: "$2 per seat/month", "Free unlimited seats for 3 months"; a second plan at the same $2 adds "up to 18% off Google Workspace retail prices" if you buy Workspace through F6S; "We may charge more for Gladmin in the future" | Free (3 months per the site) | Super admin plus domain-wide delegation; the discount needs "Talk to a human" | [listing](https://workspace.google.com/marketplace/app/gladmin/524713351037), [gladmin.ai](https://gladmin.ai/) [D] |
| MOZAYK | €290 excl. VAT per year per organisation, or €29/month monthly; MSP multi-organisation "on quote" | 30-day trial, no card | — | [mozayk-workspace.com](https://mozayk-workspace.com/) [D] |
| GW Cadet | $49.99/month per domain with 2 admin seats (+$15 per extra admin); $500/year; schools and nonprofits $350/year | 50 changes free, no card, no time limit; "Listing is always free, and only changes that succeed count" | — | [listing](https://workspace.google.com/marketplace/app/gw_cadet/72688054574) [D] |
| SheetOps | "Free of charge with paid features"; price not on listing | Yes | — | [listing](https://workspace.google.com/marketplace/app/sheetops/41642477312) [D] |
| AdminSheet Pro | Paid "Pro" not priced on listing | First 100 operations free, no card | — | [listing](https://workspace.google.com/marketplace/app/adminsheet_pro/888820086604) [D] |
| DoiT AdminPulse | Free | Free | — | [listing](https://workspace.google.com/marketplace/app/doit_adminpulse_for_workspace/639424393187) [D] |
| MonitorWorkspace | After beta: Pro $1/user/mo, Business $3/user/mo, both "12-month minimum commitment"; Enterprise custom. Beta: "1 year free for founding members" | Free tier "Up to 50 users, forever" on the site but "Up to 10 users" on the listing (conflict) | Super admin, domain-wide delegation, and your own Google Cloud project | [pricing](https://www.monitorworkspace.com/pricing), [listing](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533) [D] |
| AccessReview | Team $39/mo or $390/yr (75 accounts); Business $89 or $890 (250); Scale $179 or $1,790 (600) | 7-day money-back | — | [listing](https://workspace.google.com/marketplace/app/accessreview_for_google_workspace/807381421723) [D] |
| ezPanel | "$15 or 15€ for the google account per year" for bulk features | Basic features free | Runs only while the window stays open | [listing](https://workspace.google.com/marketplace/app/ezpanel/1077868250335) [D] |

- Reach Seats' onboarding claims: "<5 min to first insight", "No setup wizard, no onboarding call", first sync "Usually under 2 minutes" — [Reach Seats](https://reachseats.com/) [D]
- MonitorWorkspace's onboarding requires a Google Cloud project, with a "why GCP project" guide — [listing](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533) [D]
- ezPanel: "When you generate reports or perform bulk action the program will run until the windows is open. Do not close the pop up or sidebar" — [ezPanel listing](https://workspace.google.com/marketplace/app/ezpanel/1077868250335) [D]

### Inferences
- My arithmetic, annual cost for a 50-user domain: WorkspaceRadar €180; MOZAYK €290; GW Cadet $500; Reach Seats $468 ($39 × 12); AccessReview $390 for a different job; MonitorWorkspace Pro $600 (50 × $1 × 12) after the beta; Gladmin $1,200 if its $2/seat is ever charged, $0 today.
- Gladmin's "save up to 18%" is a reseller discount on the Workspace bill, not licence reclamation. It is a strong headline against WorkspaceRadar's savings number: a buyer may compare "up to 18% off every seat" with "€X from idle seats", even though the two can be combined.
- Nobody else ungates a savings figure for free in a web app. G License Manager is free but shows no figures, and Reach Seats ends at a 7-day trial.

### Gaps
- SysCloud's price for licence optimisation, SheetOps' and AdminSheet Pro's paid prices, and Workspace Audit's current business pricing were not found.
- Reach Seats' real post-June-2026 prices are unknown; the page has not been updated.

## What do Marketplace numbers and reviews say?

### Takeaway
Review evidence on licence tools is almost empty. G License Manager has 1M+ installs and no review text, and the new licence-capable entrants (Gladmin, MOZAYK, GW Cadet) have no reviews at all. Praise across admin tools is for time saved on bulk work, plain language, automatic daily scans and support. Complaints are about quota errors, Google blocking the app, and tools that require leaving a window open.

### Cited Findings
- G License Manager: 1M+ installs, 5-star average; no review text embedded in the listing — [listing](https://workspace.google.com/marketplace/app/g_license_manager/315466259547) [D]
- Workspace Audit (37K+, 33 ratings). The newest embedded reviews are all 5 stars and cluster in April and May 2026, with repeated phrasing: "The detailed reports made complex compliance issues easy to resolve" (2026-05-11); "Detailed reporting capabilities make it easy to resolve complex compliance and security issues quickly" (2026-04-29); "This tool's detailed reporting capability made complex compliance issues easy to resolve" (2026-04-20). One concrete review: "'Fix setting', 'Learn more', 'Accept risks' - so easy" (2026-04-30). And from 2026-01-15: "Fantastic that it scans our domain automatically everyday to help us stay secure" — [listing](https://workspace.google.com/marketplace/app/workspace_audit_by_appsedu/837561032142) [M]
- Inactive User Inventory: 3.8 from 11, 1M+ installs; no review text embedded — [listing](https://workspace.google.com/marketplace/app/inactiveuserinventory/718809722883) [D]
- MonitorWorkspace (2 ratings), 2026-05-22: "We were doing offboarding manually — chasing down email forwards, revoking app access, digging through the Admin Console for role assignments ... The Roles & Rights audit alone saved us hours on our last compliance review" — [listing](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533) [M]
- AdminSheet Pro (12 ratings, 4.9):
  - 2026-04-26: "I thought I'd have to learn command-line GAM to manage our non-profit ... It's the perfect tool for an 'accidental admin' like me"
  - 2026-04-20: "kept getting the 'Resource has been exhausted' error halfway through my syncs. AdminSheet Pro's auto-pausing feature completely solved this"
  - 2026-04-26, 4 stars: "I really wish it had a Chrome Device Management module"
  - 2026-07-01: "pro sub is very fairly priced"
  — [listing](https://workspace.google.com/marketplace/app/adminsheet_pro/888820086604) [M]
- DoiT AdminPulse, 2026-01-28: "I had been doing health checks manually and this tool has saved me a ton of time"; 2025-04-25: "There's an extremely high chance that this tool will find a gap that you never even considered" — [listing](https://workspace.google.com/marketplace/app/doit_adminpulse_for_workspace/639424393187) [M]
- xFanatical Foresight, 3.7 stars: "Google Blocked it after allowing me to download it" (2022-11-17); "Google said it's blocked for trying to access sensitive information. My Workspace admin approved the app, but I still can't use it" (2021-03-13) — [listing](https://workspace.google.com/marketplace/app/xfanatical_foresight/659443922444) [M]
- Gladmin, MOZAYK, GW Cadet, ShiftControl and AccessReview: "No reviews" — listings as cited above [D]
- No reviews of Reach Seats or SysCloud's licence feature were found (as on 2026-11-05).

### Inferences
- The April–May 2026 Workspace Audit cluster repeats phrasing so closely that I would treat it as a likely review campaign. That is an inference I cannot prove; it repeats the 2026-11-05 note with more examples.
- The "accidental admin" and "learn command-line GAM" wording is the SMB single-admin buyer that WorkspaceRadar targets, and it shows up on a bulk-ops tool, not a licence tool.
- The xFanatical complaints show what broad scopes cost: apps asking for sensitive access get blocked by Google or by admin policy. That supports WorkspaceRadar's narrow-scope stance.

### Gaps
- The full review lists (beyond about 10 embedded per listing), and therefore low-star reviews, were not reachable without a browser.
- G2 and Capterra could not be fetched (Cloudflare block), so nothing newer than 2026-11-05 comes from them.

## Which competitor features does WorkspaceRadar lack, and what scopes would they need?

### Takeaway
Most gaps need no new or only Admin SDK scopes. The cheapest to close are: an Archived User or Gmail-only downgrade recommendation, bulk licence assignment, a DNS email-authentication check (SPF, DKIM, DMARC: no Google scope at all), daily scans and a settings-change timeline, "accept risk" dismissal, a multi-tenant MSP mode, and viewer roles. Offboarding with Drive or Calendar transfer can use the Admin SDK Data Transfer API rather than Drive content scopes. Mailbox transfer, Gmail monitoring and Drive-sharing audits are the ones that need restricted Gmail or Drive scopes (MonitorWorkspace went through a CASA Tier 2 assessment for this).

### Cited Findings
Feature, who has it, and the scope it appears to need. Scope names are my mapping from the consent strings, unless a vendor states them.

| Feature WorkspaceRadar lacks (per the brief) | Who has it | Scope signal from their listing | Tier |
|---|---|---|---|
| Recommend converting to **Archived User** or **Gmail-only** licence (not only release) | SysCloud; G License Manager ("consider leveraging archiving license") | Licensing scope (G License Manager holds `apps.licensing`) | Same scope WorkspaceRadar holds |
| **Bulk assign / update / export licences** (including for new hires) | G License Manager, SheetOps, GW Cadet, Gladmin | "View and manage Google Workspace licenses" | Same scope |
| **Other products' licences** (Google Voice, Vault, Gemini, AppSheet, Chrome, Cloud Identity) | MOZAYK (Voice), Gladmin, SheetOps | Licensing scope | Same scope |
| **Offboarding workflow**: suspend → transfer Drive/Calendar → delete, scheduled | Gladmin, MOZAYK, i.Admin, Advanced Admin, xFanatical | "View and manage data transfers between users" (`admin.datatransfer`) plus user write | Admin SDK; user write is the `admin.directory.user` scope that Google did not verify for WorkspaceRadar (CLAUDE.md, 2026-11-03) |
| **Leaver mailbox transfer**, Gmail content monitoring | MonitorWorkspace | Gmail read, insert, settings | Restricted; MonitorWorkspace states "CASA Tier 2 assessed" |
| **Restore recently deleted users** | Gladmin, AdminSheet Pro | User provisioning write | Admin SDK write |
| **Natural-language chat to run admin tasks** | Gladmin | Domain-wide delegation | — (WorkspaceRadar's step 4, not built) |
| **Daily scan + settings-change timeline** (regression alerts) | Workspace Audit | `cloud-identity.policies.readonly` ("See policies in your Cloud Identity Organization") | Not a Gmail/Drive content scope; classification not checked |
| **100+ settings checks with a compliance score** | Workspace Audit, DoiT AdminPulse | Cloud Identity policies | As above |
| **"Fix it" deep link and "Accept risk"** per finding | Workspace Audit | None | No scope |
| **SPF / DKIM / DMARC / MX checks** | DoiT, MOZAYK, MonitorWorkspace (DNS Check), Gladmin (guidance) | Public DNS | No Google scope |
| **Public or external Google Groups; groups with external members** | Workspace Audit, DoiT, AccessReview, MonitorWorkspace (group health) | Groups read; groups settings (`apps.groups.settings`) | Admin scopes |
| **External/public Drive sharing; orphaned shared drives** | Workspace Audit, MOZAYK | MOZAYK uses full Drive | Restricted if done through Drive file access; whether Reports Drive audit events are enough was not checked |
| **Mobile / ChromeOS device inventory** | DoiT, Gladmin, MOZAYK, SheetOps, GW Cadet | Mobile and ChromeOS metadata scopes | Admin SDK |
| **Alias inventory; app passwords** | DoiT | Directory read | Admin SDK |
| **Multi-tenant / MSP mode** | SheetOps (partner service account), MOZAYK ("Prestataire" plan) | Domain-wide delegation per client | Architecture, not a scope |
| **Viewer roles and delegation inside the tool** | Reach Seats (admin and viewer), MOZAYK (per-member roles), Advanced Admin | None | No scope |
| **HR integrations and webhooks** (BambooHR, Lucca, PayFit; n8n, Make, Zapier) | MOZAYK; ShiftControl (HR-attribute dynamic groups) | None on the Google side | No scope |
| **Manager-led access reviews** with tamper-evident (HMAC-chained) evidence | AccessReview | Directory read | Admin SDK |
| **Other SaaS** (M365, GitHub, Slack, Zoom, Jira) | Reach Seats, ShiftControl | Other providers | Out of scope |
| **Meeting-room booking clean-up** | MOZAYK | Calendar resources plus full Calendar | Calendar |
| **Per-row result after a bulk run** (success / already done / failed with a reason) | GW Cadet | None | No scope |

Sources for the rows: the listings and pages cited in the profiles above — [G License Manager](https://workspace.google.com/marketplace/app/g_license_manager/315466259547), [Workspace Audit](https://workspace.google.com/marketplace/app/workspace_audit_by_appsedu/837561032142), [SysCloud](https://help.syscloud.com/how-to-optimize-google-workspace-license-cost-with-syscloud), [Gladmin](https://workspace.google.com/marketplace/app/gladmin/524713351037), [MOZAYK](https://mozayk-workspace.com/), [GW Cadet](https://workspace.google.com/marketplace/app/gw_cadet/72688054574), [SheetOps](https://workspace.google.com/marketplace/app/sheetops/41642477312), [AdminSheet Pro](https://workspace.google.com/marketplace/app/adminsheet_pro/888820086604), [DoiT AdminPulse](https://workspace.google.com/marketplace/app/doit_adminpulse_for_workspace/639424393187), [MonitorWorkspace](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533), [AccessReview](https://workspace.google.com/marketplace/app/accessreview_for_google_workspace/807381421723), [Reach Seats](https://reachseats.com/), [i.Admin](https://workspace.google.com/marketplace/app/iadmin/134861696396), [Advanced Admin](https://workspace.google.com/marketplace/app/advanced_admin/197429892973), [xFanatical Foresight](https://workspace.google.com/marketplace/app/xfanatical_foresight/659443922444), [ShiftControl](https://workspace.google.com/marketplace/app/shiftcontrol/227648260921) [D]

Features in the brief that I found **no** competitor offering together: activity-based dormancy (Reports) joined to per-SKU list prices in EUR; "realisable now" vs "at renewal"; wrong edition for the domain; shared mailboxes on paid seats; Gemini add-on utilisation; storage check before release (MOZAYK has a storage view); undo of an approved licence action; a weekly briefing email; raw Google API responses as per-seat evidence. Some vendors have parts of this: Reach Seats' "shows exactly why it was marked inactive" is a lighter version of per-seat evidence, and MOZAYK estimates savings from the admin's prices — sources above [D].

### Inferences
- **Highest-value, lowest-cost gaps for WorkspaceRadar** (no new scope or a same-tier scope):
  1. An Archived User / Gmail-only downgrade as a proposal type next to "release". SysCloud and G License Manager both lead with it, and it fits leavers whose data must be kept.
  2. An SPF/DKIM/DMARC check in the security section: it needs no Google scope, and three competitors and Google's own guidance surface it.
  3. "Accept risk / dismiss" on findings, plus a deep link to the console page.
  4. Daily scans for security findings, if cost allows. Workspace Audit's most concrete praise is the daily automatic scan.
  5. Voice and other add-on licences in the price table.
- **Gaps that collide with the project's constraints:** full offboarding needs `admin.directory.user` write, which Google did not verify for WorkspaceRadar (suspensions off, ruling 91). Mailbox transfer and Drive-sharing audits need restricted scopes (CLAUDE.md Rule 1).
- **Positioning risk:** Gladmin owns "AI admin for Google Workspace, free". WorkspaceRadar's distinct claims are the money (per-SKU EUR, now vs renewal), activity-based evidence and undo, not "AI agent".
- **MSP mode** is a distribution lever that three competitors (SheetOps, MOZAYK, Reach Seats' multi-org) now advertise. It needs no new Google scope class, but it is an architecture change.

### Gaps
- Google's sensitive or restricted classification of `cloud-identity.policies.readonly`, `apps.groups.settings`, `admin.datatransfer` and the Gmail settings scopes was not checked against Google's scope list in this pass. Verify before any decision.
- Whether WorkspaceRadar already covers some rows (for example Archived User suggestions or Voice licences) was taken only from the brief; check the code before acting.
- Whether Reports API Drive audit events could support an external-sharing finding without Drive scopes was not researched.
