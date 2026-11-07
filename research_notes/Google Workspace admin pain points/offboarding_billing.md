# Google Workspace pain around offboarding, licensing and billing (5 to 300 users)

Researched 2026-11-05. **How to read the evidence:**

- **Reddit could not be read.** `reddit.com` refuses this research tool's fetcher, the search tool rejects it as a domain filter, and unfiltered queries naming r/gsuite or r/sysadmin returned no Reddit results. This file therefore contains **no Reddit evidence, not even snippets**, so a repeated pain there is neither confirmed nor ruled out. The Google Workspace Admin Community (`support.google.com/a/thread`) also did not surface; older Google Cloud Community threads did, and those URLs often 404 after a move to `discuss.google.dev`.
- **Evidence grades used below.** DOC = Google's own documentation. VENDOR = a vendor or consultant article, which has a product to sell and rarely shows first-hand data. ANECDOTE = one person's report. REPEATED = several independent people or sources.
- **Google's help moved.** Many `support.google.com/a/answer/...` links now redirect to `knowledge.workspace.google.com`.
- **Quotes** come from pages read through a summarising fetch tool. Check the wording against the page before publishing any quote.
- **Conflict of interest.** WorkspaceRadar's own page ranks for the Archived User query. It is not used as evidence here.

## What goes wrong when someone leaves, and what admins forget

### Takeaway
Google's tools cover each piece (Drive transfer, Calendar transfer, mail routing, Vault), but no single step does all of them, and the ordering has an irreversible trap: delete without transferring and the content goes after 20 days. "What gets forgotten" is documented almost only by vendors, so the mechanics are solid and the frequency is unmeasured.

### Cited Findings
**Deletion and Drive (DOC)**
- At deletion, "If you don't transfer the content to another user, the content is deleted"; to transfer from a deleted user you must restore them within 20 days. Options "require no fee", but licence fees still apply to the account holding the data — [Google: options to preserve former employee data](https://knowledge.workspace.google.com/admin/getting-started/options-to-preserve-former-employee-data?hl=en)
- "Transferring files doesn't affect who has access to the files", so a transfer does not clean up sharing — [same page](https://knowledge.workspace.google.com/admin/getting-started/options-to-preserve-former-employee-data?hl=en)
- Suspending keeps files usable: collaborators "will retain their ability to view, edit, and collaborate", and events the user created "remain visible on invitees' calendars" — [Google: suspend a user](https://knowledge.workspace.google.com/admin/users/suspend-a-user-temporarily)
- API trap: in the Data Transfer API, `PRIVACY_LEVEL` defaults to `SHARED`, so both `PRIVATE` and `SHARED` must be specified to move all files. The doc warns its list may be out of date, and the text I read did not label the row as Drive, though its wording is about files — [Google: transfer parameters](https://developers.google.com/workspace/admin/data-transfer/v1/parameters). A vendor says the default "will quietly skip every unshared file" — [MageSheet, 2026-10-01](https://magesheet.com/blog/automate-google-workspace-onboarding-offboarding). This concerns the API; I did not establish whether the console's transfer behaves the same.
- The console's admin transfer does not move items in Trash, Google Maps files, anything to or from external accounts, or unorganised files. A transfer over 36 hours "is unsuccessful and will stop" and must be restarted. Google says to suspend the owner first, and that the previous owner can still edit transferred files unless their account is deleted or permissions change. All three parties get a confirmation email — [Google: transfer Drive files to a new owner](https://knowledge.workspace.google.com/admin/drive/transfer-drive-files-to-a-new-owner-as-an-admin)

**Calendar (DOC)**
- The Calendar transfer covers only "future, non-private events in the source user's primary calendar that include at least one guest or resource"; booked resources are released only if `RELEASE_RESOURCES` is set — [Google: transfer parameters](https://developers.google.com/workspace/admin/data-transfer/v1/parameters)
- VENDOR: "Recurring events organised by the leaver do not transfer with the account", so the meeting loses its organiser and can't be edited. Unconfirmed by Google's docs, and it sits awkwardly with the transfer rule above, so test before repeating it — [Workspace Migration Services, checked 2026-10-24](https://workspacemigration.services/security/google-workspace-offboarding)

**Mail (DOC, plus VENDOR)**
- For a suspended user, "New email and calendar invitations are blocked" — [Google: suspend a user](https://knowledge.workspace.google.com/admin/users/suspend-a-user-temporarily). The same is true of archived users per a search summary of Google's page — [Google: archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
- So mail to a leaver stops arriving unless someone sets up routing. Google lists forwarding to another Workspace address once data is preserved, plus Vault export and the data migration service — [Google: options to preserve data](https://knowledge.workspace.google.com/admin/getting-started/options-to-preserve-former-employee-data?hl=en). A Google community FAQ (about 2022) also lists address maps for redirecting mail — [Google community FAQ](https://www.googlecloudcommunity.com/gc/Community-Blogs/FAQs-How-to-manage-users-for-your-Google-Workspace-account/ba-p/433522)
- VENDOR, undated, promotes its own product and offers no original data: archiving before routing is set up stops new mail, deleting too early can drop Vault protections, and external auto-forwarding rules keep sending data out — [Inbox Zero checklist](https://www.getinboxzero.com/blog/post/employee-email-offboarding-checklist)

**Shared drives and groups (mostly VENDOR)**
- Files in shared drives belong to the drive; My Drive content can be moved there first — [Google: options to preserve data](https://knowledge.workspace.google.com/admin/getting-started/options-to-preserve-former-employee-data?hl=en)
- REPEATED across two vendors: removing a leaver from a shared drive before checking whether they were the only manager "leaves a drive nobody can administer" — [Workspace Migration Services](https://workspacemigration.services/security/google-workspace-offboarding); [MageSheet](https://magesheet.com/blog/automate-google-workspace-onboarding-offboarding). This is advice, not measured incidence, and I found no Google page describing the case.
- Remove the leaver from "all groups and shared drives" — [ShiftControl, 2025, sells a product](https://shiftcontrol.io/learn/offboarding-employees-google-workspace). Check "Teams or Groups" for ownership before the last day — [Runbook Foundry on DEV, year not shown](https://dev.to/runbookfoundry/it-offboarding-checklist-template-for-microsoft-365-and-google-workspace-same-day-steps-582n)

**Third-party access (VENDOR, weak)**
- REPEATED across vendors: OAuth grants need their own step. "Google does not document suspension as revoking an OAuth grant already issued to a third-party app", so treat them as live until removed — [MageSheet](https://magesheet.com/blog/automate-google-workspace-onboarding-offboarding). Also: "review OAuth grants separately" — [Workspace Migration Services](https://workspacemigration.services/security/google-workspace-offboarding); third-party apps with authorised tokens can still reach a mailbox after lockout, and a password change revokes tokens only "for certain Google products" — [Inbox Zero checklist](https://www.getinboxzero.com/blog/post/employee-email-offboarding-checklist)
- Conflict: on app passwords, Workspace Migration Services contradicts itself ("Password reset revokes app passwords" versus "revoked separately") — [same page](https://workspacemigration.services/security/google-workspace-offboarding). Do not repeat a claim on this without Google's page.
- Google's suspend page does not address forwarding, third-party apps or SSO — [Google: suspend a user](https://knowledge.workspace.google.com/admin/users/suspend-a-user-temporarily)
- Adjacent market signal: the repo's CLAUDE.md §5 (internal note from 2026-09-23, not re-verified today, so no URL offered) records Terrier matching Workspace suspension against card spend to find SaaS still billing for departed staff.

**A published list of mistakes (VENDOR)**
- J3 Systems (IT services firm, updated 2026-07-12, no client data) lists "treating a suspended account as fully offboarded", "removing a licence without reviewing data" and "forgetting renewal dates" among 13 mistakes — [J3 Systems](https://www.j3systemsgroup.com/resources/articles/google-workspace-licensing-mistakes/)

### Inferences
- The repeated, documented risk is sequence: suspend, transfer, route mail, then licence action. The damaging version (content gone after the 20 day window) is a strong candidate for a pre-release warning in the existing release flow.
- A leaver check is a better fit for current scopes than a leaver tool. See the scope table in the last section.

### Gaps
- No source measures how often any of these failures happens at 5 to 300 users.
- No first-hand incident report of a lost-data offboarding was found (Reddit is the likely place, and was unreadable).
- I could not read the current Google page on deleting a user (the URL I tried 404'd) or confirm what happens to group ownership at deletion.
- Whether the console's Drive transfer has the API's `SHARED` default. Google's console page does not use those terms.

## The Archived User licence, and the surprise of paying for a suspended user

### Takeaway
Paying full price for a suspended user is plainly documented and is a real source of confusion, with three separate Google pages explaining it. The Archived User licence is the official answer, but its price is not public, it is not self-evidently available to every Business admin, and it still costs money every month.

### Cited Findings
- "Suspended users are charged the same as active users"; leaving them means you stay billed — [Google: I got charged for too many users](https://knowledge.workspace.google.com/admin/billing/i-got-charged-for-too-many-users). That Google has a troubleshooting page named this way is itself a signal.
- Applies to both plans: "Suspended accounts are still charged at the same rate as active accounts on both the Annual billing plan and the Flexible plan"; delete to avoid charges. Seen as a search excerpt — [Google: suspend a user](https://knowledge.workspace.google.com/admin/users/suspend-a-user-temporarily)
- Archiving is supported on Business Starter, Standard and Plus, and Enterprise Standard and Plus. "To archive a user, you might need an Archived User subscription". If the option is not available, Business and Enterprise customers must contact a Google sales rep or partner — [Google: archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
- Archiving frees the active licence: it "becomes available to reassign to another user within 24 hours". Add-ons such as Vault stay unless removed — [same page](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
- Unarchive trap: with no matching free licence, "the unarchiving process fails and the user remains archived" — [same page](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
- Archived accounts count toward pooled storage: Business Standard is "2 TB times the number of End Users, including Archived Users" — [Google: storage FAQ](https://knowledge.workspace.google.com/admin/storage/google-workspace-storage-faq-for-admins)
- Without an Archived User subscription, a user can be archived during the deletion process. This is a less known route, and I did not establish its cost — [Google: archive former employee accounts](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts)
- **Price is not public.** "Google doesn't publish AU pricing on its public pricing page", with reseller estimates of $2 to $7 per user per month — [Google Workspace reseller article, undated, about 2026](https://googleworkspaceresellers.com/google-workspace-archived-user-license-cost/). Zenphi gives the same range in a search summary — [Zenphi](https://zenphi.com/cost-of-google-workspace-proven-strategies-of-optimization/). Both are unofficial. Treat as estimates.
- **Conflict on Business Starter.** A vendor says it "is NOT offered" for Starter — [YeshID, May 2023, older](https://www.yeshid.com/post/tired-of-paying-the-subscription-cost-of-suspended-users-try-the-google-workspace-archived-user-license). Current Google docs list archiving on Starter — [Google](https://knowledge.workspace.google.com/admin/users/archive-former-employee-accounts) — and a Starter Archived SKU `1010340005` exists — [Google: Licensing API products and SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products). Google's current docs win; the older claim looks outdated.
- Community question, one data point: an admin asked for programmatic seats-used versus seats-available, plus archived seats and their average age. The reply pointed to the free GAM command-line tool (March 2022, older) — [Google forum thread](https://discuss.google.dev/t/how-can-we-access-license-usage-information-using-api/83364)

### Inferences
- A cost comparison for each leaver (keep suspended at full rate, archive at a price the admin declares, or transfer and delete) fits the product's provenance model. The Archived User price would have to be `ADMIN_DECLARED`, because no public figure exists.
- Detecting these seats is feasible with current scopes: the Licensing API exposes Archived User SKUs, and Directory exposes suspended and archived status. **Check the `archived` field name against the Directory reference before building;** it was not fetched today.
- The storage note matters for messaging. Archiving does not stop a leaver's data from using the pool, and it may also be why a pool has more room.

### Gaps
- No first-hand admin report of the suspended-user bill shock was readable. The pain is inferred from Google's own troubleshooting page and vendor framing.
- No minimum quantity, annual versus flexible terms, or official price for Archived User licences. Also unclear: whether every direct-billed Business admin can buy one from the console, or whether a sales contact is needed.

## What surprises admins on their bills

### Takeaway
Annual lock-in is the best-evidenced surprise, in Google's docs and in many recent unverified Trustpilot complaints. Most of those complaints are from very small accounts and concern signing up, not a seat reduction. Evidence is thin for automatic licensing, reseller invoices, and pooled-storage bill changes.

### Cited Findings
**Annual commitment and seat reduction (DOC)**
- "You can only reduce the number of licenses (and reduce your monthly payment) when it's time to renew your plan." On yearly payment, the full term is billed at the end of the first month — [Google: understand bills and charges](https://knowledge.workspace.google.com/admin/billing/understand-google-workspace-bills-and-charges)
- On Annual, "your bill stays the same even if you delete a user" — [Google: charged for too many users](https://knowledge.workspace.google.com/admin/billing/i-got-charged-for-too-many-users)
- **The reduction is not automatic.** The admin must select "Auto-renew my contract with fewer licenses" under Renewal options, then delete or move users before renewal. "We renew your annual commitment for the number of user accounts you have that day", and unused licences are dropped — [Google: reduce user licenses](https://knowledge.workspace.google.com/admin/billing/reduce-user-licenses)
- Suspended users still hold seats, so they count at that renewal unless removed or moved — inferred from [Google: reduce user licenses](https://knowledge.workspace.google.com/admin/billing/reduce-user-licenses) and [Google: charged for too many users](https://knowledge.workspace.google.com/admin/billing/i-got-charged-for-too-many-users)

**Renewal timing (be careful: the sharpest detail is from Squarespace, not Google)**
- For Workspace sold through **Squarespace**: "all Google Workspace subscriptions and filled seats renew automatically by default", "Unfilled seats are removed at renewal", "You're charged 15 days before your renewal date", a reminder comes 30 days before, and disabling auto-renew in the 15 day window does not stop that renewal. The page frames this around Squarespace billing and says direct signups are managed through the Admin console, so **do not present these as Google's direct-billing rules** — [Squarespace help](https://support.squarespace.com/hc/en-us/articles/205812258-Google-Workspace-pricing-billing-and-invoices)
- The Workspace terms require notice "at least 15 days before the end of the then-current Order Term" to stop renewal — [Google Workspace terms, search excerpt](https://workspace.google.com/terms/premier_terms/)
- Switching from Annual to Flexible after the trial takes effect only on the renewal date; the date is under "Plan renewal" in the subscription. Reseller customers are sent to their reseller — [Google: manage payment plan and renewal](https://knowledge.workspace.google.com/admin/billing/manage-your-payment-plan-and-renewal)

**Complaints (ANECDOTE, but REPEATED as a theme)**
- Trustpilot: 1.3 of 5 from 167 reviews. Self-selected and unverified, and mostly very small accounts. 2026 examples: "I had unknowingly committed to a one-year contract, and cancellation would require paying out the entire contract" (Sept); "I'm stuck in an annual Google Workspace contract" (July); "I feel tricked into a year long contract" (Sept); "with only a couple of days until my account renews for a year" (Sept); "didn't notice the 'don't automate renew' section showing dates after 1 year" (Aug) — [Trustpilot](https://www.trustpilot.com/review/workspace.google.com)
- Limits: on the page read, no review mentioned being unable to reduce seats or paying for suspended users. A search summary also mentioned a $364 "closeout fee" and users being locked into yearly contracts per directory user; I did not see these on the page I read, so do not cite without opening the other pages — [Trustpilot](https://www.trustpilot.com/review/workspace.google.com)
- Hacker News, February 2023 (older): "No refunds. So it's literally lock-in for a year", answered by another commenter saying a discount for an annual commitment makes that fair — [HN](https://news.ycombinator.com/item?id=34827236)

**Price rises and Gemini (DOC plus press)**
- Gemini was bundled from 15 January 2025. Existing monthly plans repriced from 17 March 2025 "or at renewal date with an Annual/Fixed-term plan, whichever is later". Very small businesses moved from 7 July 2025 — [Google blog, updated 28 April 2025](https://workspace.google.com/blog/product-announcements/empowering-businesses-with-ai)
- Business Standard went from $12 to $14 — [PhoneArena](https://www.phonearena.com/news/google-workspace-business-price-increase_id166680). PCMag reported it was unclear whether customers could opt out of the bundle — [via Yahoo, search summary](https://tech.yahoo.com/ai/articles/google-adds-gemini-ai-workspace-121240457.html). Google's post describes no opt-out — [Google blog](https://workspace.google.com/blog/product-announcements/empowering-businesses-with-ai)
- Google says it notifies at least 30 days before a price rise; mid-month changes are prorated — [Google: bills and charges](https://knowledge.workspace.google.com/admin/billing/understand-google-workspace-bills-and-charges)
- 2026: no announced increase found, but this rests on price-roundup blogs — [Drag](https://www.dragapp.com/blog/google-workspace-pricing/); one SEO page is titled "Price Hike 2026", not checked — [Leadsmonky](https://leadsmonky.com/google-workspace-price-hike-save-guide/). Treat as unconfirmed.

**Other bill mechanics**
- Add-ons: delete or unlicense a user mid-month and "we charge you for the full month for that license" — [Google: bills and charges](https://knowledge.workspace.google.com/admin/billing/understand-google-workspace-bills-and-charges)
- Recently deleted users: "any outstanding charges for that user will appear on your next bill" — [Google: charged for too many users](https://knowledge.workspace.google.com/admin/billing/i-got-charged-for-too-many-users)
- Automatic licensing applies to unlicensed existing users and to new ones — [Google: how licensing works](https://knowledge.workspace.google.com/admin/billing/how-licensing-works). "A top-level automatic-licensing rule can assign paid subscriptions to service accounts" — [J3 Systems, VENDOR](https://www.j3systemsgroup.com/resources/articles/google-workspace-licensing-mistakes/)
- Reseller invoices: a Google reseller amendment says Google invoices the reseller monthly in arrears whichever plan the reseller selects, which suggests a customer's timing may differ. It is a reseller template, seen as a search excerpt — [Google reseller terms](https://workspace.google.com/terms/reseller/automatic_migration_to_commerce_billing_terms/)

### Inferences
- The specific sharp edge for the product is the renewal option. Deleting users is not enough unless the admin also picked "fewer licenses", per Google's documented steps. A check that says so at the right moment would add value that a savings number alone does not.
- Trustpilot suggests annual lock-in anger comes mostly from people who did not know they had committed, which is a slightly different audience than the buyer this product targets. Do not over-read it.

### Gaps
- No admin reports on automatic licensing surprises, reseller invoices, or bills changing because of pooled storage. These stay unconfirmed as pains.
- Google's own direct-billing rules on auto-renew defaults, charge date and reminder timing were not found; the page I read on payment plans does not state them. The Squarespace figures may or may not carry over. The Workspace terms' 15 day notice is the only Google-sourced number.

## Forecasting cost and preparing for renewal

### Takeaway
I found no evidence of admins specifically asking for a bill forecast. There is evidence around the edges: Google's reminder and "fewer licenses" flow, a request for a programmatic seat report, and a vendor naming missed renewal dates as a mistake. This is an open question, not a validated pain.

### Cited Findings
- "Annual commitments usually can be reduced only at renewal"; a missed date can lock in unneeded licences for another term — [J3 Systems, VENDOR](https://www.j3systemsgroup.com/resources/articles/google-workspace-licensing-mistakes/)
- An admin wanted a repeatable report of seats used versus available and archived seats; the community answer was GAM, a command-line tool (2022) — [Google forum](https://discuss.google.dev/t/how-can-we-access-license-usage-information-using-api/83364)
- A Google referral partner says the annual bill is "pinned to the highest number of seats you ever provision during the year", and that the Flexible premium "easily pays for itself the first time you'd otherwise be stuck paying for unused annual licenses". It reports watching businesses lock in the annual plan but gives no numbers, and its one worked case is hypothetical — [Googally, 2026](https://www.googally.com/blog/workspace-annual-vs-monthly)
- **Renewal date is not in the admin-facing API this app holds.** The Licensing API's product and SKU tables have no renewal or price field — [Google: products and SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products). The Reseller API `Subscription` carries `renewalSettings` and `plan.commitmentInterval` (start and end) — [Google: Subscription resource](https://developers.google.com/workspace/admin/reseller/v1/reference/subscriptions), under scope `apps.order` or `apps.order.readonly` — [Google: subscriptions.get](https://developers.google.com/workspace/admin/reseller/v1/reference/subscriptions/get). Its docs describe subscriptions "managed by the reseller". The repo's CLAUDE.md records it as closed to direct customers (Rule 3).

### Inferences
- For a self-serve product, the renewal date has to be **admin-declared**. That matches the existing `plan_type` and price override patterns. A one-question prompt ("when does your plan renew?") would allow reminders ahead of the renewal date without any scope. The 15 day notice in Google's terms is one sourced deadline to design around.
- A forecast of "next bill" is partly computable already: assigned seats from Licensing, list price, plan type. Billing history and the real invoice are not available by API, so it stays an estimate.

### Gaps
- What SMB admins do instead, in their own words (spreadsheets, calendar reminders, reseller reminders). Nothing readable; probably on Reddit. **The brief's question "what do they do instead" is only answered by the GAM data point.**

## Storage: pooled limits, and who uses the storage

### Takeaway
Yes on visibility: Reports API usage data gives per-user storage and a domain-wide shared drive total using a scope the app already holds, with no content scope. No per-shared-drive figure is available without a further scope. Google's console already ranks heavy users and shared drives, so this is not an empty gap, and evidence of how often SMBs hit the limit is thin.

### Cited Findings
**Limits (DOC)**
- Business Starter 30 GB, Standard 2 TB, Plus 5 TB, each times end users including Archived Users; storage starts partial and rises after a $30 USD subscription payment — [Google: storage FAQ](https://knowledge.workspace.google.com/admin/storage/google-workspace-storage-faq-for-admins)
- Over the org limit: at once, users can't add photos to Google Photos. At 25% over or 14 days, whichever comes first, Drive uploads, new files and Meet recordings are blocked. Sign-in, email, view and download continue — [same page](https://knowledge.workspace.google.com/admin/storage/google-workspace-storage-faq-for-admins)
- Individual user limits take effect immediately — [same page](https://knowledge.workspace.google.com/admin/storage/google-workspace-storage-faq-for-admins)

**What the console already gives (DOC)**
- "Users using the most storage" and "Shared drives using the most storage", each with a full ranked list. Lag up to 24 hours; admins only see summaries — [Google: review storage use](https://knowledge.workspace.google.com/admin/storage/review-storage-use-across-your-organization). Set limits per shared drive by OU — [Google: set storage limits, search summary](https://support.google.com/a/answer/12002975?hl=en)

**What the Reports API gives, with the scope the app holds (DOC)**
- Per user: `drive_used_quota_in_mb`, `gmail_used_quota_in_mb`, `gplus_photos_used_quota_in_mb`, `total_quota_in_mb`, `used_quota_in_mb`, `used_quota_in_percentage` — [Google: user accounts usage parameters](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/user/accounts), called through `userUsageReport.get`, which requires `admin.reports.usage.readonly` — [Google: userUsageReport.get](https://developers.google.com/workspace/admin/reports/reference/rest/v1/userUsageReport/get)
- Domain: `total_quota_in_mb`, `used_quota_in_mb`, `drive_used_quota_in_mb`, `gmail_used_quota_in_mb`, `team_drive_used_quota_in_mb` (shared drive total) — [Google: customer accounts parameters](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/customer/accounts). I did not fetch the customer-usage method's scope page; assume but verify the same scope. Note `total_quota_in_mb` returns a negative value for "customers enrolled in G Suite Business" (same page), so check it live.
- Lag: storage reports 1 to 3 days; usage data through the API kept 15 months — [Google: data retention and lag](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times)
- Not available: per-shared-drive storage in these parameters (only the domain total), and owner metrics exclude shared drives — [Google: Drive usage parameters](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/user/drive)
- Not available: an absolute count of files owned per user; only added, removed and delta — [same page](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/user/drive)

**Demand signals**
- VENDOR content is plentiful, which shows search demand but not incidence: [FileRev](https://filerev.com/blog/find-uses-space-workspace/), [Xsquare](https://xsquare.com.sg/google-workspace-pooled-storage-limit/), [SysTools](https://www.systoolsgroup.com/updates/pooled-storage-limit/), [Master Concept](https://masterconcept.ai/learning-articles/googleworkspace/google-workspace-pooled-storage-limit-exceeded-what-should-i-do/)
- "The Admin console tells you which accounts are large, but not what's inside them", and suspended accounts never fully cleaned up keep using the pool — [Overdrive, VENDOR, 2026-07-30](https://www.overdrive.tools/blog/workspace/google-workspace-storage-full)
- "Additional licenses may increase pooled storage, but they can also create unnecessary recurring cost" — [J3 Systems, VENDOR](https://www.j3systemsgroup.com/resources/articles/google-workspace-licensing-mistakes/)
- Community threads on pool confusion exist (Business Starter pool, per-user add-on not adding to the pool), seen in search only and about 2023 — [thread](https://www.googlecloudcommunity.com/gc/Workspace-Q-A/Business-Starter-pooled-storage-not-working/m-p/610780?nobounce); [thread](https://www.googlecloudcommunity.com/gc/Workspace-Q-A/Pooled-Storage-not-Including-additional-per-user-storage/m-p/662625?nobounce)

### Inferences
- The product's distinct angle is not "who uses storage" (the console ranks that) but **joining storage to the seat decision**: how much of the pool sits on suspended or dormant accounts, what a leaver would release, and whether a seat being kept only for storage costs more than added pool. **Caution:** on Business editions the pool is a figure per end user, so removing a seat also shrinks the pool. A release could push a tight tenant over the limit, and that deserves a check before any release is proposed.
- File-level cleanup ("what's inside") needs `drive.metadata.readonly`, which is restricted. Staying out means not competing with Overdrive or FileRev there.

### Gaps
- No readable data on how often 5 to 300 user businesses actually hit the limit.
- No Google source for a date of pooled storage enforcement. The FAQ page does not give one.

## Which scope each pain needs

### Takeaway
Most detection and pricing is reachable with today's four scopes. Doing the transfer, seeing group and shared drive ownership, or reading third-party app grants per user would need further sensitive scopes. Anything about file inventories or mailbox settings is restricted. **One correction to the brief: Calendar scopes appear not to be restricted.** Google's restricted list has no Calendar section.

### Cited Findings
| Pain | Today's four scopes | Further scope needed | Source |
|---|---|---|---|
| Suspended users paying full rate | Yes. Directory status plus Licensing SKU | None | [Licensing SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products) |
| Archived User seats and unarchive mapping | Yes. Archived SKUs and their unarchival SKU are listed | None | [Licensing SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products) |
| Per-user storage held by a leaver; domain totals; shared drive total | Yes. `admin.reports.usage.readonly` | None | [userUsageReport.get](https://developers.google.com/workspace/admin/reports/reference/rest/v1/userUsageReport/get); [accounts parameters](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/user/accounts) |
| Was a leaver's data transfer, suspension, archive or deletion done? | Yes. Admin log events `SUSPEND_USER`, `ARCHIVE_USER`, `DELETE_USER`, `CREATE_DATA_TRANSFER_REQUEST` | None. Assumes the `admin.reports.audit.readonly` scope covers this log | [Admin user settings events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-user-settings) |
| Mail routing or monitor changes | Partly. `MAIL_ROUTING_DESTINATION_ADDED`, `CREATE_EMAIL_MONITOR` events; no mailbox delegation event listed | None for those events | [same](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/admin-user-settings) |
| Which apps a leaver authorised (from history) | Partly. Token log `authorize`, `revoke`, `activity` with `app_name`, `scope`; retained 6 months, so it misses older grants | `admin.directory.user.security` for current tokens | [Token events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/token); [tokens.list](https://developers.google.com/workspace/admin/directory/reference/rest/v1/tokens/list); [retention](https://knowledge.workspace.google.com/admin/reports/data-retention-and-lag-times) |
| Groups a leaver belongs to or owns | No | `admin.directory.group.readonly` (`groups.list` takes `userKey`) | [groups.list](https://developers.google.com/workspace/admin/directory/reference/rest/v1/groups/list) |
| Run a Drive or Calendar transfer | No | `admin.datatransfer` (read-only variant: `admin.datatransfer.readonly`) | [transfers.insert](https://developers.google.com/workspace/admin/data-transfer/v1/reference/transfers/insert); [scope list](https://developers.google.com/identity/protocols/oauth2/scopes) |
| List a leaver's files, or shared drives and their managers | No | **Restricted**: `drive.metadata.readonly`, `drive.readonly` | [Drive scopes](https://developers.google.com/workspace/drive/api/guides/api-specific-auth) |
| Mail delegation, forwarding settings, filters | No | **Restricted**: `gmail.settings.basic`, `gmail.settings.sharing`; the latter needs a service account with domain-wide delegation | [Gmail scopes](https://developers.google.com/workspace/gmail/api/auth/scopes); [restricted list](https://support.google.com/cloud/answer/13464325?hl=en) |
| Read a leaver's calendar | No | `calendar.readonly`. Reported sensitive, not restricted | [restricted list](https://support.google.com/cloud/answer/13464325?hl=en), which has families for Gmail, Drive, Fit, Chat, Data Portability, Photos Ambient and Health; [third-party guide, search summary](https://docs.unified.to/skills/google-calendar-oauth-app/SKILL.md) |
| Renewal date, commitment end | No | `apps.order.readonly`, but reseller-oriented. Use admin-declared instead | [subscriptions.get](https://developers.google.com/workspace/admin/reseller/v1/reference/subscriptions/get); [Subscription](https://developers.google.com/workspace/admin/reseller/v1/reference/subscriptions) |
| Real invoice, Archived User price | No API found | None available; admin-declared | [Licensing SKUs](https://developers.google.com/workspace/admin/licensing/v1/how-tos/products) (no price field) |
| Bill forecast estimate, renewal checklist | Yes, as an estimate from seats and list price | None | Inference from the rows above |

- Sharing exposure partial signal, no extra scope: `num_owned_items_with_visibility_shared_externally_*` and `anyone_with_link` deltas, by user. They are net changes, not totals, so they are not a file count — [Drive usage parameters](https://developers.google.com/workspace/admin/reports/v1/appendix/usage/user/drive)
- Drive audit events carry `owner`, `doc_title` and `visibility` on the events I could read; the page is 342,000 characters and I read under a third, and did not confirm `change_owner` — [Drive log events](https://developers.google.com/workspace/admin/reports/v1/appendix/activity/drive). Using that log could show a leaver's recently active files without a Drive scope, limited to 6 months and to files with events. Check edition availability before relying on it.

### Inferences
- The clean no-new-scope offer is an **"incomplete offboarding" finding**: a suspended or recently deleted user, plus their storage held, plus whether a `CREATE_DATA_TRANSFER_REQUEST` or routing event exists, plus the euro cost of the seat. All of that fits today's scopes and Rule 8's approve-first model, and it gives a deadline for deleted users inside Google's 20 day window.
- The cheapest scope upgrades are `admin.directory.group.readonly` (read) and `admin.datatransfer` (the one act admins need most). They need a further Google review but are not on the restricted list. I infer "sensitive" from their absence on that list; Google's scope page does not print a tier for them, so confirm in the Cloud console's Data Access page.
- Mail delegation and file inventories should stay out, per CLAUDE.md §3. Instead the app can tell the admin exactly which console page to use.

### Gaps
- Not verified that `admin.reports.audit.readonly` is what `activities.list` requires for each log, though the scope's own description is "View audit reports". Customer usage scope likewise.
- Calendar's sensitive tier comes from Google's restricted list (Calendar absent, though the page read was truncated) and a third-party guide. Google's Calendar auth page prints no tier. Confirm in the Cloud console.
- Whether a direct customer can call the Reseller API for its own subscription was not tested; CLAUDE.md records it as closed.
