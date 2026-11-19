# Buyer voice and demand: what SMB Google Workspace admins want from licence and audit tools (as of 19 Nov 2026)

Read first. **Reddit was not read** (policy). **G2, Capterra, TrustRadius and PeerSpot returned HTTP 403 or failed** to the fetch tool, so review-site evidence below comes from **search-result summaries only** (tagged `[SNIPPET]`), not from reading the reviews. **Marketplace listing pages load, but review text does not render** to the fetch tool: install counts, ratings and prices were readable, review bodies were not. **Spiceworks**: two searches returned zero Spiceworks threads. Tags: `[READ]` page fetched; `[SNIPPET]` search summary only; `[DOC]` Google documentation; `[VENDOR]` seller of a fix. Quotes come back through a summarising fetch model and may be trimmed; check against the link before publishing any. This builds on `research_notes/Google Workspace admin pain points/community_complaints.md` (5 Nov 2026) and does not repeat it. **Recurrence:** Strong = 4+ independent sources incl. first-hand admins; Medium = 2-3; Weak = one anecdote, or vendor/docs only.

## 1. What do admins request from licence / inactive-user / audit tools, and which features recur?

### Takeaway
First-hand requests for a "licence tool" are rare in what was readable. What recurs is narrower: (a) a reliable list of truly inactive accounts that excludes the traps (never-signed-in, shared mailboxes, archived users, mail-client-only users), and (b) a safe way to offboard, because admins keep paying for departed users' licences rather than risk losing data in Google's transfer flow. On review sites, the recurring complaints about incumbents are complexity (GAT) and price for small organisations (BetterCloud, Workspace Audit).

### Cited Findings

**A. "Give me the inactive accounts as a CSV", solved by one GAM line. Recurrence: Medium (2 GAM threads, 2021 and 2025, plus Apps Script tutorials).**
- Sep 2025, a Czech secondary-school admin: "can I got csv with accounts who are not longer active (e.g. one year), because we would like to delete this accounts?" Answer: `gam redirect csv ./LastLogin.csv print users lastlogintime`, then a row filter `lastLoginTime:date<-365d`. Asker, 17 Sep 2025: "gam is a great tool, now I can find inactive accounts very quickly." `[READ]` — [GAM group, 1-17 Sep 2025](https://groups.google.com/g/google-apps-manager/c/y9BcrEV8PIk)
- Same thread, the traps a naive list falls into: the filter "does count 'never' as over 365 days ago", and the export includes archived users and accounts such as shared mailboxes; the replier added a second filter to exclude a "Terminated Staff" OU. `[READ]` — same link
- Last login is not trusted as the signal: "the 'last login date' doesn't appear to be a reliable metric", because users reading mail in a client show "when they logged in to set up, but not any more recently." Replies point to Reports API usage fields (`gmail:timestamp_last_access`, `gmail:timestamp_last_imap`, `drive:last_active_usage_time`) and share an Apps Script calling `AdminReports.UserUsageReport.get`. `[READ, but 2021]` — [GAM group, Mar 2021](https://groups.google.com/g/google-apps-manager/c/gzQSa_NvThQ)
- A Jan 2025 GAM thread asks "What causes 'last login time' to be updated?" (title and summary only). `[SNIPPET]` — [GAM group, Jan 2025](https://groups.google.com/g/google-apps-manager/c/XiR0EQOr6nY)
- Native console: the Users list has a "Last sign in" column with approximate times ("2 months ago") and "Hasn't signed in"; "Data lag time from a couple of hours up to 3 days." `[DOC, SNIPPET]` — [Google help](https://knowledge.workspace.google.com/admin/reports/view-your-users-last-sign-in?authuser=0). A script publisher says the UI "does not support advanced filtering or sorting to find these inactive users". `[VENDOR, SNIPPET]` — [xFanatical](https://xfanatical.com/blog/print-inactive-users-in-google-workspace/)

**B. Offboarding fear keeps licences paid. Recurrence: Strong within one thread (≈12 distinct posters, May-Nov 2026), single venue.**
- Thread "Data transfer upon user account deletion", 20 replies, last activity 7 Nov 2026. Opening post, 20 May 2026: "The ability to transfer data from one user to another upon account deletion has been a key feature in Workspace. Why was it removed?" `[READ]` — [discuss.google.dev](https://discuss.google.dev/t/data-transfer-upon-user-account-deletion/364693)
- 18 Jun 2026: an admin is "afraid to delete users" because Looker Studio reports might be lost. 21 May: "the new workflow is a horrible user experience." 12 Jun: "a serious regression". 26 Aug: "ZERO benefit to this new workflow." 3 Sep: constant errors transferring calendar events. `[READ]` — same link
- 16 Sep 2026: "a blatant money grab", because it is easier to keep a licence partially active than to transfer data. 23 Jun: the "Archive account" route is not a real option. 25 Jun: support redirected the poster to paid Google Cloud Care. `[READ]` — same link
- 31 Oct and 2 Nov 2026: posters report the in-flow transfer "seems to be restored", with a different UI. `[READ]` — same link. So the acute regression is partly fixed, but the fear it created is on record.

**C. Incumbent review themes (G2 search summaries, not read). Recurrence: Medium.**
- GAT Labs on G2: 4.9/5 from ~40 reviews; complaint themes are "complex configuration", "complex setup", features "deeply nested within the interface", hard to understand the product lineup, "slow and inefficient performance", mixed support. Praise: reporting, automation. `[SNIPPET]` — [G2 GAT Labs](https://www.g2.com/products/gat-labs-general-audit-tool/reviews)
- BetterCloud: G2 theme "Expensive" in ~10 reviews; G2 summary says it lacks adequate pricing options for small organisations; a small-company reviewer using it only for Workspace found cost higher than preferred; a PeerSpot reviewer dropped it to cut costs; a GetApp reviewer had trouble cancelling an auto-renewal. `[SNIPPET]` — [G2 BetterCloud](https://www.g2.com/products/bettercloud/reviews), [PeerSpot](https://origin.peerspot.com/products/bettercloud-reviews), [GetApp](https://www.getapp.ca/reviews/90565/bettercloud)
- TrustRadius review title (May 2023): "BetterCloud, a necessary tool for managing Google Workspace where Admin Console is lacking". `[TITLE only, 403 on fetch, old]` — [TrustRadius](https://www.trustradius.com/reviews/bettercloud-2023-05-10-10-48-59)
- Workspace Audit (AppsEDU): Capterra 4.9 from 9; G2 has one review; a G2 reviewer says pricing "is quite high, especially if you're working with a tight budget". `[SNIPPET]` — [Capterra](https://www.capterra.com/p/10035570/Workspace-Audit/), [G2 pricing](https://www.g2.com/products/workspace-audit/pricing)

**D. Admin-control requests on Google's own forum are about Gemini, not licences. Recurrence: Medium.**
- Most-replied feature request on the admin-console tag: "Admin Control to Enable Gemini Chat Deletion for My Workspace Domain", 65 replies, active 21 Jul 2026. Others: disable web search in Gemini by default (Oct 2026), YouTube channel blocking (Aug 2026). No licence or inactive-user thread appeared on that tag page. `[READ, index only]` — [discuss.google.dev admin-console tag](https://discuss.google.dev/tag/admin-console/392)
- Unanswered, 6 Nov 2026: "Downgrade from Starter to Base", 0 replies. `[TITLE]` — [discuss.google.dev](https://discuss.google.dev/t/downgrade-from-starter-to-base/411542)

**E. New and adjacent tools seen in 2026 (supply side). `[READ]` unless noted.**
- **MonitorWorkspace** (Lokentra), updated 14 May 2026: user directory with last login, 2SV, storage, licences; flags "unused seats and role drift"; also Gmail and Chat monitoring, security events, group health. Needs a Super Administrator and a Google Cloud project for a service account (domain-wide delegation). Free to 10 users; Pro $1/user/month annual; Business $3/user/month. — [Marketplace](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533)
- **SysCloud licence optimisation add-on**: dormant = low or no **login activity and app usage activity** over time; recommends Gmail-only or Archived User licences. Thresholds and price not stated; page © 2025. — [SysCloud help](https://help.syscloud.com/how-does-google-workspace-license-optimization-add-on-determine-which-paid-google-workspace-users-are-inactive-and-should-be-converted-to-archived-or-gmail-only)
- **G License Manager**: free, "1M+", updated 20 Jan 2026, still a Sheets add-on with a "cost saving opportunities" module. — [Marketplace](https://workspace.google.com/marketplace/app/g_license_manager/315466259547)
- **Inactive User Inventory** (New Visions Cloudlab): 1M+ installs, roughly 11 reviews on one localised page. `[SNIPPET]` — [Marketplace](https://workspace.google.com/marketplace/app/inactiveuserinventory/718809722883)
- **Mozayk Workspace** admin toolbox incl. inactive-user checks, updated 2 Nov 2026, no reviews. `[SNIPPET]` — [Marketplace](https://workspace.google.com/marketplace/app/mozayk_workspace/134120895719). **Hiview "User Detector" (beta)**: page now 404. `[SNIPPET]` — [Hiview](https://hiviewsolutions.com/inactive-user-detector/)

### Inferences
- The free path (GAM, Apps Script, the console column) solves "list inactive accounts" for anyone technical. What it does not solve, per the posters' own caveats, is **correctness** (never-signed-in, shared mailboxes, archived users, IMAP-only users) and **what to do next safely**. A paid tool's evidence for value sits there, not in the list itself.
- The offboarding thread is the clearest 2026 first-hand link between admin behaviour and wasted licences: people keep paying because deleting feels risky. A "release safely" flow (check transfers done, offer Archived User, undo) addresses a voiced fear; a bare "these seats are dormant" does not.
- SysCloud's description (login + app usage, Gmail-only/Archived recommendations, Classroom mentioned) looks Education-oriented, but it overlaps the activity-based signal. It is one more reason not to claim "no competitor uses activity".
- MonitorWorkspace's $1-3/user and super-admin + Cloud-project setup is the closest 2026 SMB comparator; its setup is heavier than an OAuth Marketplace app.

### Gaps
- No Marketplace review text could be read for any competitor (JS-rendered). A person with a browser should read reviews on G License Manager, Inactive User Inventory, Workspace Audit, AdminSheet and MonitorWorkspace, sorted by newest.
- G2/Capterra review bodies not read (403). The themes above are G2's AI summaries, which may distort.
- No first-hand SMB (≤300 users) post asking for a licence tool by name was found.

## 2. What objections stop admins installing third-party admin apps, and how do successful apps overcome them?

### Takeaway
Direct first-hand objections ("I won't install that") were not found in readable sources. What exists is the mechanism admins are told to fear (persistent OAuth access, super-admin impersonation) and Google controls that let admins block unconfigured apps. Free bulk tools with **write** scopes still reach 1M+ installs, so scope fear is not absolute; free price, Sheets familiarity and being "the admin's own tool" appear to carry them.

### Cited Findings
- Admin-facing guide: an app's power is "the intersection of its approved scopes AND the impersonated user's roles. This is why it is a best practice not to let the app impersonate a Super Admin." `[SNIPPET]` — [Medium, "Can you trust that app?"](https://medium.com/@nwaarbroek/can-you-trust-that-app-a-workspace-admins-guide-to-api-security-f33c178e70b3)
- A security vendor notes authorised apps "can retain persistent access to user data". `[VENDOR, SNIPPET]` — [JumpCloud](https://jumpcloud.com/blog/7-risky-oauth-permissions)
- Google lets admins set unconfigured apps to basic-profile scopes only, and restrict high-risk Gmail, Drive and Chat scopes. `[DOC/VENDOR, SNIPPET]` — [Google](https://knowledge.workspace.google.com/admin/apps/control-which-apps-access-google-workspace-data?authuser=1), [1Password guide](https://support.1password.com/saas-manager-block-third-party-apps-in-google-workspace/)
- Some vendors offer a custom-role alternative to super admin, with "a slight limitation imposed by Google". `[VENDOR, SNIPPET]` — [Secureframe](https://support.secureframe.com/en/articles/15111494-restrict-third-party-oauth-apps-in-google-workspace-while-keeping-secureframe-connected)
- Counter-evidence to scope fear: G License Manager requests "user provisioning on your domain" and licence management, and shows 1M+; AdminSheet (bulk edits) 143K+ (from the 5 Nov notes). `[READ]` — [G License Manager](https://workspace.google.com/marketplace/app/g_license_manager/315466259547)
- "Use GAM instead" in its own words: "gam is a great tool, now I can find inactive accounts very quickly" (school admin, Sep 2025). `[READ]` — [GAM group](https://groups.google.com/g/google-apps-manager/c/y9BcrEV8PIk). GAM is also cited as able to do "extreme damage" (prior notes, Dito 2021).
- Heavy setup is accepted by some sellers: MonitorWorkspace requires a Super Administrator plus a Google Cloud project hosting a service account. `[READ]` — [Marketplace](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533)
- Distrust of Google's own incentives spills over: offboarding posters call Google's flow "a blatant money grab" (Sep 2026). `[READ]` — [discuss.google.dev](https://discuss.google.dev/t/data-transfer-upon-user-account-deletion/364693)

### Inferences
- With no first-hand "I refused to install X" evidence, the scope objection should be treated as plausible but unproven. The things successful apps share in this sample are being **free**, **sheet-based** (admin keeps the data), and **old enough to have installs**. The last cannot be bought.
- Admins already suspect Google of upselling around licences. A tool that says "here is what you can stop paying Google" lines up with a voiced resentment; that is copy material, not a feature gap.

### Gaps
- No readable first-hand objection posts (Reddit and Spiceworks were the likely sources; neither available).
- No data on how many Workspace tenants set "unconfigured apps" to blocked, which would bound the reachable market.

## 3. MSP / reseller angle: do they want multi-tenant licence-waste views, and is this a bigger buyer?

### Takeaway
Every MSP multi-tenant signal found is vendor-side: GAT+ (multi-tenancy in beta), Augmentt, Patronum's MSP guide and partner programme, NinjaOne's MSP licence-reassignment content. No first-hand MSP asking for a licence-waste dashboard was found. A 2026 reseller margin squeeze is claimed by resellers, unverified with Google; it pushes small partners toward distributors and value-added services. Resellers earn on seats, so cutting seats works against them; non-reselling MSPs do not have that conflict.

### Cited Findings
- GAT+ multi-tenancy brings "internal or client-owned" domains into one platform; subscriptions must cover all active users on a domain; billing USD (US/CA) or EUR; pricing by quote; a "Become a Partner" link without details. A search summary says multi-tenancy is "currently in beta, with some functionality limited". `[READ + SNIPPET, VENDOR]` — [GAT Labs](https://gatlabs.com/google-workspace-multi-tenancy-management/), [GAT guide](https://gatlabs.com/blogpost/multi-tenancy-google-workspace-guide/)
- Augmentt Engage offers MSPs a multi-tenant view of Google Workspace. `[VENDOR, SNIPPET]` — [Augmentt](https://augmentt.com/5-ways-to-manage-google-workspace-more-effectively/)
- Patronum partner programme: training, marketing, technical support, "exclusive pricing and recurring annual revenue"; tiers not published. List price ~$8/user/year (Patronum+ $16); UK G-Cloud 15 (Jan 2026) £6 and £12/user/year. `[VENDOR, SNIPPET]` — [Patronum partners](https://www.patronum.io/partner-with-us), [G-Cloud pricing PDF](https://assets.applytosupply.digitalmarketplace.service.gov.uk/g-cloud-15/documents/721111/320572579718947-pricing-document-2026-01-19-1447.pdf), [Patronum MSP guide, Mar 2026](https://www.patronum.io/managing-multiple-google-workspace-tenants-msp-guide)
- NinjaOne (RMM for MSPs) publishes "How MSPs can streamline Google Workspace license reassignment for departing users": tie offboarding to reclamation, keep a licence pool, trigger from PSA/ticketing. `[VENDOR, SNIPPET]` — [NinjaOne video](https://www.ninjaone.com/videos/msp-growth/how-msps-can-streamline-google-workspace-license-reassignment-for-departing-users/), [NinjaOne blog](https://www.ninjaone.com/blog/streamline-google-workspace-license-reassignment/)
- Spin.ai rebuilt its partner programme around "protecting partner margins". `[VENDOR, SNIPPET]` — [Spin.ai](https://spin.ai/blog/protecting-partner-margins-an-inside-look-at-the-new-spin-ai-partner-program/)
- Reseller squeeze, **claimed by a reseller selling a transfer service**: "Standard margins are dropping to a level where reselling Google Workspace simply stops making sense for many partners"; "smaller partners may lose their reseller console entirely after July 1, 2026"; itGenius wants ~50 managed seats to take a book. `[READ, VENDOR, unverified with Google]` — [itGenius](https://www.itgenius.com/partner/)
- A guide says Google announced the Google Cloud Partner Network in Dec 2025, live Q1 2026 with a six-month transition (Select, Premier, Diamond); margins unpublished, "12 to 18 percent" by industry estimate; direct resellers need ~100 seats, smaller ones go through distributors such as Ingram Micro. `[SNIPPET, secondhand]` — [cloudinsight](https://cloudinsight.cc/en/blog/google-workspace-reseller)
- Resellers can provision several subscriptions within one domain ("Partial Domain Licensing") via the Reseller API, subject to availability. `[DOC, SNIPPET]` — [AppDirect help](https://help.appdirect.com/producthelp/ManageandsellISVs/Google/partial-domain-license)
- Customers on a reseller must reduce through the reseller's process; during an annual term "you cannot reduce the number of licenses". `[SNIPPET]` — [Noventiq](https://docs.noventiq.com/ph-en/subscriptions/google-workspace-decrease-amount-of-resources)
- 5 Nov notes: MSP multi-tenant pain was "vendors only", unconfirmed first-hand. This round found the same.

### Inferences
- MSPs are a **plausible** larger buyer (one contract, many tenants, already pay per-tenant tooling), but nothing found shows MSPs asking for licence-waste views. The evidence is vendors building for them, which shows a market theory, not demand.
- If Google did cut reseller margins in 2026, resellers have a reason to sell services on top (audits, savings reviews) and also a reason not to shrink seat counts. Pitch to MSPs as "keep the client, prove value at renewal", not as "cut your billed seats". Inference only.
- A multi-tenant view is a real build (one connection per client tenant, consent per tenant). Given no first-hand demand, it is a bet, not a validated gap.

### Gaps
- Google's 2026 partner terms (margins, console thresholds) could not be confirmed from Google.
- No MSP forum (MSPGeek, Spiceworks MSP, r/msp) was readable or returned results.
- No competitor's MSP price list was found.

## 4. Free alternatives (GAM, Apps Script, console reports, Looker Studio / BigQuery): what they do and what a paid tool adds

### Takeaway
GAM gives a last-login CSV in one command, and the Reports API usage fields are reachable from GAM or Apps Script for those who know them. Free tools produce lists, not decisions: none in this sample price the seats, separate shared mailboxes or never-signed-in users by default, track change over time, or handle the release and the renewal date.

### Cited Findings
- GAM last-login export and 365-day filter, with caveats on "never", archived users and shared mailboxes. `[READ]` — [GAM group, Sep 2025](https://groups.google.com/g/google-apps-manager/c/y9BcrEV8PIk)
- Reports API usage fields via GAM or Apps Script (`AdminReports.UserUsageReport.get`). `[READ, 2021]` — [GAM group](https://groups.google.com/g/google-apps-manager/c/gzQSa_NvThQ)
- Apps Script templates: xFanatical lists users with `lastLoginTime` older than N days (default 30) to the execution log; Labnol uses a 6-month cutoff and can delete (off by default). `[SNIPPET]` — [xFanatical](https://xfanatical.com/blog/print-inactive-users-in-google-workspace/), [Labnol](https://labnol.org/remove-inactive-workspace-users-220307)
- Console: Users → Last sign in column, lag up to 3 days; Accounts user report filterable and exportable. `[DOC, SNIPPET]` — [Last sign-in](https://knowledge.workspace.google.com/admin/reports/view-your-users-last-sign-in?authuser=0), [Accounts report](https://knowledge.workspace.google.com/admin/reports/user-reports-accounts?authuser=5)
- Education only: Google's inactive account policy, with Gmail-only or Archived User licences as options; Vault-retained users not inactive until retention ends. `[DOC, SNIPPET]` — [Google](https://support.google.com/a/answer/16110912), [techies-for-schools, Oct 2025](https://groups.google.com/g/techies-for-schools/c/B3nIdqD4xDk)
- Free Marketplace tools at scale: G License Manager (licences in a sheet, 1M+), Inactive User Inventory (1M+). `[READ/SNIPPET]` — links in §1E

### Inferences
- What a paid tool can add over these, each tied to a caveat posters raised: (1) exclusions by default (shared mailboxes, never-signed-in, archived, service accounts); (2) activity beyond login (IMAP/mail-client users); (3) price per seat and the renewal date, which no free tool joins; (4) history, so "dormant for 3 scans" beats a one-off CSV; (5) a safe release that respects data transfer.
- The technical GAM user is not the buyer: one command covers them. The buyer is the owner-admin who would never open a terminal. GAM thread posters skew to schools.

### Gaps
- **Looker Studio / BigQuery export** was not researched in this round; which editions get BigQuery export of Workspace logs was not verified. Do not state edition eligibility from memory.
- No evidence on how many SMB admins use GAM versus the console only.

## 5. Willingness to pay: price points, per-user vs flat, payment triggers

### Takeaway
2026 SMB admin tools cluster at **$1-3 per user per month** (MonitorWorkspace) or **~$8-16 per user per year** (Patronum), with free incumbents (G License Manager, Inactive User Inventory) at 1M+ installs, and flat-fee K-12 tools at ~$950+/year (Workspace Audit). "Too expensive for a small org" is the main recurring complaint about BetterCloud and appears for Workspace Audit. No first-hand quote naming a trigger to pay was found.

### Cited Findings
| Tool | Model | Price | Date / source |
|---|---|---|---|
| MonitorWorkspace | per user, annual | Free ≤10 users; $1/user/mo Pro; $3/user/mo Business; Enterprise custom | listing updated 14 May 2026 `[READ]` — [Marketplace](https://workspace.google.com/marketplace/app/monitorworkspace/193124600533) |
| Patronum | per user/year | $8 (Patronum+ $16); UK £6 / £12 | G-Cloud 15, Jan 2026 `[SNIPPET]` — [PDF](https://assets.applytosupply.digitalmarketplace.service.gov.uk/g-cloud-15/documents/721111/320572579718947-pricing-document-2026-01-19-1447.pdf) |
| Workspace Audit (AppsEDU) | flat per year | from $950; edu tiers $950 / $1,450 / $2,450 | `[SNIPPET]` — [Capterra](https://www.capterra.com/p/10035570/Workspace-Audit/), [G2](https://www.g2.com/products/workspace-audit/pricing) |
| GAT+ | quote; must cover all active users | not public | `[READ]` — [GAT Labs](https://gatlabs.com/google-workspace-multi-tenancy-management/) |
| BetterCloud | quote | "Contact Us" | `[SNIPPET]` — [G2 pricing](https://www.g2.com/products/bettercloud/pricing) |
| G License Manager | free | free | listing 20 Jan 2026 `[READ]` |

- BetterCloud "Expensive" theme (~10 G2 reviews), "lacks adequate pricing options for small organizations"; PeerSpot reviewer "eventually dropped it to cut costs". `[SNIPPET]` — [G2](https://www.g2.com/products/bettercloud/reviews), [PeerSpot](https://origin.peerspot.com/products/bettercloud-reviews)
- Workspace Audit: "pricing is quite high, especially if you're working with a tight budget." `[SNIPPET]` — [G2](https://www.g2.com/products/workspace-audit/pricing)
- Price sensitivity toward Google itself: an HN user cancelled Workspace over Gemini-driven price increases and then could not manage or delete shared drives without a paid licence (11 May 2026). `[READ]` — [HN 48100451](https://news.ycombinator.com/item?id=48100451). "Not everyone wants to pay for a dedicated AI license" (19 Nov 2026). `[READ]` — [HN 50556026](https://news.ycombinator.com/item?id=50556026)

### Inferences
- A flat €5/€15 a month is cheaper than MonitorWorkspace's $1/user once a tenant passes ~5-15 users, so list price alone is unlikely to be the blocker. A flat fee may also read as "small tool" next to per-user pricing; no evidence either way.
- The only payment motive visible in the sources is cost resentment toward Google. That favours a pitch tied to a concrete invoice event (renewal, a price notice) rather than an ongoing subscription to "monitoring".

### Gaps
- No first-hand "I paid because..." or "I cancelled because..." statement for any SMB licence tool.
- No conversion or churn data for any Marketplace admin app.

## 6. Seasonality and timing: renewal, year-end, Google price rises 2025-2026

### Takeaway
On the Annual Plan, licences cannot be removed until renewal, and Google recommits to the number of user accounts on renewal day: **the renewal date is the moment a saving becomes real.** The last confirmed list increase took effect from 17 Mar 2025 (Starter $6→$7, Standard $12→$14, Plus $18→$22). As of Sep-Nov 2026, the sources found no confirmed new across-the-board 2026 list increase. 2026 changes are AI add-on restructuring (AI Expanded Access from 1 Mar 2026; AI Ultra Access removed, May 2026) and new-customer promotions.

### Cited Findings
- "After you start your paid subscription on the Annual Plan, you can't remove licenses until it's time to renew your annual contract." Exception: during the free trial, switch to Flexible to drop unassigned licences. `[DOC, SNIPPET]` — [Google](https://knowledge.workspace.google.com/admin/billing/reduce-annual-plan-licenses-during-free-trial)
- "On the day your contract is set to renew, we renew your annual commitment for the number of user accounts you have that day. We remove any licenses you're not currently using from your commitment, and your payment goes down." `[DOC, SNIPPET]` — [Google, Reduce user licenses](https://knowledge.workspace.google.com/admin/billing/reduce-user-licenses)
- 2025 increase timeline: announced 15 Jan 2025; new customers 16 Jan; existing Flexible from 17 Mar 2025; annual at renewal after 17 Mar 2025; very small business pricing to update from 7 Jul 2025. US list: Starter $6→$7, Standard $12→$14, Plus $18→$22. `[READ, secondary; cites Google]` — [Cloudspress, 24 Sep 2026](https://www.cloudspress.com/google-workspace-price-increase-explained-what-changed-and-what-youll-pay-in-2026/), citing [Google blog](https://workspace.google.com/blog/product-announcements/empowering-businesses-with-AI)
- A customer's notice, quoted on HN 6 Jul 2025: "your Google Workspace Business Plus subscription price will be automatically updated to $22.00* per user, per month". `[READ]` — [HN 44484861](https://news.ycombinator.com/item?id=44484861)
- No confirmed 2026 list increase: Cloudspress (24 Sep 2026) found "no confirmed official notice" of a new 2026 list-price increase; a search summary says Shipmail found Starter still $7 on 1 Nov 2026. `[READ / SNIPPET]` — [Cloudspress](https://www.cloudspress.com/google-workspace-price-increase-explained-what-changed-and-what-youll-pay-in-2026/), [Shipmail](https://shipmail.to/blog/google-workspace-pricing). **Conflict:** low-quality blogs claim a 17 Mar 2026 increase of $2-4 — [ofzenandcomputing](https://ofzenandcomputing.com/google-workspace-price-increase/). They appear to mis-date the 2025 change; not trusted.
- AI Expanded Access add-on from 1 Mar 2026. `[DOC via secondary]` — [Workspace Updates, Feb 2026](https://workspaceupdates.googleblog.com/2026/02/google-workspace-ai-expanded-access.html). Google's admin notice, quoted on HN 6 May 2026: "we are removing the Workspace AI Ultra Access add-on as an offering", with existing licences moved to Expanded Access. `[READ]` — [HN 48038070](https://news.ycombinator.com/item?id=48038070)
- New-customer promotion of $3.50 / $7 / $11 for 9 Nov 2026-9 Feb 2027 is reported by one blog; promos are for eligible new customers, not renewals. `[SNIPPET, unverified]` — [Dragapp](https://www.dragapp.com/blog/google-workspace-pricing/), [Cloudspress](https://www.cloudspress.com/google-workspace-price-increase-explained-what-changed-and-what-youll-pay-in-2026/)
- Google notifies price changes in the Admin console at least 30 days ahead (policy quoted secondhand). `[SNIPPET]` — [KazPost](https://kazpost.com/google-workspace-launches-annual-plans-20-price-increase-for-monthly-users)
- The 2023 Flexible increase (Starter $6→$7.20, Standard $12→$14.40, Plus $18→$21.60, Mar 2023) is a separate, older event that blogs often conflate with 2025. `[READ]` — [Chrome Unboxed, 17 Mar 2023](https://chromeunboxed.com/google-workspace-is-increasing-its-prices-by-a-few-bucks-per-month-for-flexible-plans/)

### Inferences
- With no fresh 2026 price shock, the Product Hunt launch (24 Nov) cannot ride a "prices just went up" wave. The 2025 rise (+17-22%) is the most recent concrete hook, and resentment is still voiced in 2026 (HN, May and Nov).
- The renewal-day rule turns into a feature: "your renewal is on X; release these N seats before X and your commitment drops by €Y". That needs the renewal date, which the admin must enter if no API exposes it. Not verified here whether any API exposes it.
- Year-end: no source found showing December buying of admin tools. EU fiscal-year budget cleanup is an assumption, not evidence.

### Gaps
- No Google-issued 2026 price notice found either way; Google's pricing page and the Admin console billing notices are the authority.
- No EUR figures for the 2025 change in these sources.
- No evidence on when SMB admins buy admin tools in the year.
