# What small and mid-size Google Workspace admins complain about day to day

Read this first (applies to every section):

- **Reddit was not read at all.** `old.reddit.com` is refused by the fetch tool, and a search restricted to `reddit.com` returns "domains are not accessible to our user agent". Unrestricted searches returned no reddit.com URLs. So r/gsuite, r/googleworkspace, r/sysadmin, r/msp and r/k12sysadmin are **not represented**, apart from two third-party snapshot snippets labelled below. These subreddits were the first source in the brief, so this is the largest hole in the notes.
- **Evidence tags:** `[READ]` the thread or page was fetched. `[SNIPPET]` only a search result summary was seen, not the thread. `[TITLE]` only the title was seen on an index page. `[DOC]` Google documentation, which shows a limit but not that anyone complains about it. `[VENDOR]` a seller of the fix, whose framing is promotional.
- **Quotes:** HN and forum quotes are as returned by the fetch tool, which passes pages through a summarising model and caps quote length. They were not compared with raw HTML. Check any quote against its link before publishing it.
- **HN links:** comments were read through the Algolia API using their real IDs. The `news.ycombinator.com/item?id=` links are built from those IDs and were not opened themselves.
- **"Recurrence" counts what I saw in this sample, not how common a pain is.** Strong = 4 or more independent sources including first-hand admins. Medium = 2-3. Weak = one anecdote, or vendors and docs only.
- **Sample bias:** the most readable community, the GAM group, skews to technical admins, large domains and US K-12. Its people already script, so it under-represents the 5-300 user owner-admin. Non-business posters are named as such.

## What do admins repeatedly complain about or ask for?

### Takeaway
In what could be read, the strongest non-licence pains are (1) no bulk view of Shared Drives and who can reach them, (2) reaching a human at Google when an admin account or tenant is stuck, (3) shared mailboxes and delegation, and (4) Google Groups settings and membership upkeep. Many other pains that vendors advertise (signatures, MSP multi-tenant work, deliverability) could not be confirmed from first-hand admin posts in this sample.

### Cited Findings

**1. No bulk report of Shared Drives: members, roles, size, external exposure. Recurrence: Strong.**
- **Who:** anyone with many Shared Drives. The clearest post is from a large domain, not an SMB. Scale pain probably starts well above 10 drives, but I have no SMB post to prove that.
- A December 2025 admin with about 4,000 Shared Drives: "the Google Workspace Admin Console does **not** provide any option to export detailed Shared Drive information." A community reply: "There's no built-in bulk export for Shared Drive metadata in the Admin console today." `[READ]` — [discuss.google.dev, 8 Dec 2025](https://discuss.google.dev/t/request-feature-bulk-export-of-shared-drive-metadata-creator-storage-limit-usage-permissions/295136)
- The same complaint in 2020-21, unresolved in the visible thread: "there's not currently any good/efficient way to see how much space a given Shared Drive is using." `[READ]` — [GAM group, Feb 2021](https://groups.google.com/g/google-apps-manager/c/R7nnLVAwZq4/m/8Fa3BwYMAAAJ)
- Bulk-changing Shared Drive members is asked about on the GAM group, with no native answer in the snippet. `[SNIPPET]` — [GAM group, 2022](https://groups.google.com/g/google-apps-manager/c/icekBo8dyfM)
- The File Exposure dashboard tags content as external if it merely *could* be shared externally, for example shared with a group that allows external members, so a guide tells admins to pull actual ACLs with GAM. `[SNIPPET: the fetched page returned only the title]` — [Admin Community guide](https://support.google.com/a/community-guide/349885635/how-can-i-see-which-drive-files-are-truly-shared-externally?hl=en-IE)
- There is no central way to remove a file from everyone's "Shared with me": "You can't, there is no Drive API support for this, thus GAM can't help." Poster is a K-12 district after a phishing incident; the limit applies to businesses too. `[READ]` — [GAM group, Oct 2026](https://groups.google.com/g/google-apps-manager/c/9gVcI0800kU)
- **Workarounds:** a Drive API and Reports API script, where storage per drive must be estimated by summing file sizes (same discuss.google.dev thread); rclone or GAM (GAM thread above); paid CloudM Drive Management `[VENDOR]` — [CloudM](https://www.cloudm.io/platform/drive-management); GAT+ size columns `[VENDOR]` — [GAT Labs](https://gatlabs.com/knowledge/tech-tips/understanding-user-quota-usage-in-google-workspace-with-gat/).
- **Conflict:** the console does list the largest Shared Drives by storage `[SNIPPET]` — [TechRepublic](https://www.techrepublic.com/article/how-an-administrator-can-monitor-google-workspace-storage/). Per-drive size is therefore visible in a ranked list, while the Dec 2025 reply says it is not "directly exposed" for export.

**2. Stuck admin accounts and support that does not escalate. Recurrence: Strong. (Security-adjacent; covered here as a continuity and support pain only.)**
- **Who:** small tenants with a single super admin and no enterprise support contact.
- An admin of an apparently small company lost his sole super-admin account while travelling; Google flagged it as hijacked, four open cases gave conflicting advice, and access returned after more than 40 hours. `[READ]` — [Substack, 5 Apr 2026](https://zencapital.substack.com/p/sad-story-of-my-google-workspace). The HN discussion drew 369 points and 223 comments — [HN item 47648404](https://news.ycombinator.com/item?id=47648404) (counts from the [Algolia API](https://hn.algolia.com/api/v1/search?query=%22My%20Google%20Workspace%20account%20suspension%22&tags=story))
- Another admin in that discussion: "a single admin account is a single point of failure". Every authentication method failed during a domain migration, and they reached a human only after repeated emails and threats of legal action. `[READ]` — [HN comment 47649902, Apr 2026](https://news.ycombinator.com/item?id=47649902)
- A rarely used personal-domain super-admin failed 2FA after several years; a recovery code was not enough, and it took support plus proof of domain ownership over a few days. `[READ]` — [HN comment 48875267, Jul 2026](https://news.ycombinator.com/item?id=48875267)
- `[SNIPPET, third-party snapshot of a Reddit post; thread not read]` A paying customer says escalations go nowhere: "after a week you get the standard first level mail again" — [snapshot, ~Apr-May 2026](https://reddit.sentinel-team.org/posts/1t03mmx/snapshots/2026-05-01T23%3A12%3A39.466379Z). Another describes "Google Workspace suspended → admin locked out → business Gmail + Drive inaccessible" — [snapshot, Feb 2026](https://reddit.sentinel-team.org/posts/1qx0bcr/snapshots/2026-02-21T04%3A53%3A38.694266Z)
- Workalizer publishes many write-ups of support-forum threads on lockouts, but they are secondhand, without original links or dates seen. `[SNIPPET]` — [example](https://workalizer.com/insights/admin/google-workspace-account-recovery-navigating-access-challenges-and-admin-support). Do not count them as independent evidence.
- **Workarounds:** a second super admin (implied by comment 47649902), repeated emails and legal threats (same comment), and help from Google staff (the Substack case). Consultant checklist: alerts, billing notices and renewals can go only to a former employee's mailbox, so review contacts `[VENDOR-ish, single source]` — [J3 Systems](https://www.j3systemsgroup.com/resources/articles/google-workspace-admin-console-settings-small-business/).

**3. Shared mailboxes and delegation are awkward and partly unreliable. Recurrence: Strong, but moving because Google shipped something.**
- **Who:** every business with sales@ or support@. Your app already flags these on paid seats; the pains below are the ones next to that.
- Google now documents a "shared inbox" for Business Starter, Standard and Plus, built on delegates, "being released in phases", with the fallback "use delegated Gmail accounts instead". The page does not say whether it consumes a licence. `[READ]` — [Google help, updated 26 Oct 2026](https://knowledge.workspace.google.com/admin/users/create-a-shared-inbox?hl=en)
- Admins met it in October 2025 with doubt. One who got it says it "costs a license of Google Workspace Business/Enterprise", unlike Microsoft 365. Others asked: "Has anyone seen this feature successfully hit their org yet?" This is community opinion, not confirmed by Google. `[READ]` — [GAM group, Oct 2025](https://groups.google.com/g/google-apps-manager/c/f61ES_cWXrc)
- A delegation command reports success but the delegate cannot see the account: "the delegate still not able to view". Single post, no replies. `[READ]` — [GAM group, 30 Oct 2026](https://groups.google.com/g/google-apps-manager/c/5m9_ZsbFSRs)
- The delegate direction is opaque: seeing which accounts a given user can access has "no API call" per a GAM maintainer, so admins print delegates for all users and filter. `[SNIPPET, roughly 4 years old]` The search summary did not say which thread holds the reply; the two likeliest are [Possible to show delegation rights assigned for a user](https://groups.google.com/g/google-apps-manager/c/Z_jyb80w_5I) and [Any command line to print a specific user delegation access](https://groups.google.com/g/google-apps-manager/c/-n0f1su7_tk). Current status unverified.
- **Workarounds:** Collaborative Inbox `[DOC]` — [Google](https://support.google.com/a/users/answer/10375787?hl=en); a paid user with delegates; paid shared inbox tools (see pay section).

**4. Google Groups: settings audit, membership upkeep and mail held as spam. Recurrence: Medium-Strong (many threads, mostly older, GAM-skewed).**
- **Who:** any tenant using groups as aliases or distribution lists.
- One search returned 10 GAM threads on who can post, external members and access type, most 1-5 years old. `[SNIPPET]` Examples: [Get groups that receive external email, Feb 2023 `[READ]`](https://groups.google.com/g/google-apps-manager/c/o4iKviuTb9k), [Filter groups with whoCanPostMessage](https://groups.google.com/g/google-apps-manager/c/fmMCq2BnEAs), [Allow external members](https://groups.google.com/g/google-apps-manager/c/FQsftwLHzPM).
- The asker in the 2023 thread wanted something better than running an info command per group; the answer is a CSV export of `whoCanPostMessage` through GAM. `[READ]` Same link as above.
- A snippet reports external addresses being addable through GAM even with `allowExternalMembers` off, so setting checks alone may mislead. Single report, undated in what I saw, and the summary did not name the thread; this is the likeliest one. `[SNIPPET]` — [GAM group](https://groups.google.com/g/google-apps-manager/c/FQsftwLHzPM)
- Moving from static to dynamic groups by hand: "I'd like to reduce the number of frequently forgotten group membership changes". A dynamic group cannot be nested in a static one, so Drive and Calendar sharing must be moved one by one. Poster is a US school unit, but the mechanics transfer. `[READ]` — [GAM group, 30 Oct 2026](https://groups.google.com/g/google-apps-manager/c/RZJirJx7rZc)
- Legitimate group mail gets held as spam, enough that Google has a dedicated article, and high-confidence spam is rejected even with relaxed controls. `[DOC]` — [Google help](https://support.google.com/a/answer/2567001?hl=en), [Google KB](https://knowledge.workspace.google.com/admin/support/troubleshooting/legitimate-email-to-a-group-marked-as-spam?hl=en). A support-forum trending title reports a banned group: `[TITLE]` — [Admin Community, undated, 1 reply](https://support.google.com/a/thread/7460448/my-google-group-is-banned-please-reactivate-i-dont-see-any-spam-content-over-there-please-help-me?hl=en). I found no 2025-26 thread of admins complaining about this.

**5. Per-user mail settings have no fleet-wide view: forwarding, delegates, aliases. Recurrence: Medium (threads recur, but old).**
- Your app already flags out-of-domain forwarding, from Reports login events. The pattern reaches further: a thread on forwarding reports shows no console report in the visible text, and that filter-based forwards are a separate check. `[READ]` — [GAM group, Aug-Oct 2022](https://groups.google.com/g/google-apps-manager/c/QnnCOfdLy68)
- One search returned 10 GAM threads on listing forwards, delegates and aliases, all years old. `[SNIPPET]` — [Export users by domain alias](https://groups.google.com/g/google-apps-manager/c/QaW7sgybdas), [Pulling list of user accounts aliases](https://groups.google.com/g/google-apps-manager/c/FVel349Ylq0), [Remove delegate access and forwarding](https://groups.google.com/g/google-apps-manager/c/JNNL69RXM-8). Whether the console has since added these reports is unverified.

**6. Default-on Gemini and difficulty turning it off. Recurrence: Medium; voiced mostly in early 2025.**
- **Who:** Business edition admins who did not want AI on by default.
- "The only way to turn it off was to contact support so they could enable two hidden checkboxes in the Admin panel" `[READ]` — [HN comment 42837406, Jan 2025](https://news.ycombinator.com/item?id=42837406)
- 9to5Google reported the control "is hidden behind a conversation with Google support". `[READ]` — [9to5Google, 31 Jan 2025](https://9to5google.com/2025/01/31/google-workspace-gemini-disable-support/). Search Engine Journal reported the same. `[SNIPPET]` — [SEJ](https://www.searchenginejournal.com/googles-ai-workspace-update-sparks-confusion-around-pricing/537687/)
- See the status under "Which complaints are recent", as this is only partly fixed. (Price itself is out of scope.)

**7. Upsell prompts inside the products. Recurrence: Weak-Medium (two recent one-line comments).**
- "Now I get ads within all of the products begging me to upgrade our Workspace tiers." `[READ]` — [HN comment 49533740, Sep 2026](https://news.ycombinator.com/item?id=49533740). A second: "Google does this as well with Google Workspace with administrators. It's super annoying." `[READ]` — [HN comment 49807271, Sep 2026](https://news.ycombinator.com/item?id=49807271)

**8. Google changes behaviour quietly, and admins cannot tell what reached their tenant. Recurrence: Medium (assembled from separate pains, so partly my inference).**
- Directory Contacts stopped working in the "To" field: "this option now appears to be removed"; "There's no toggle to re-enable that old behavior as far as I can tell." The workaround was a dynamic group kept current by Apps Script. No Google reply. `[READ]` — [discuss.google.dev, 20 Jun 2025](https://discuss.google.dev/t/directory-contacts/192156)
- Phased rollouts leave admins comparing notes: "None of the workspaces I have access to have this." `[READ]` — [GAM group, Oct 2025](https://groups.google.com/g/google-apps-manager/c/f61ES_cWXrc)
- 2025 Drive sharing changes were real and tenant-visible, with dated cut-overs of 22 Sep and 8 Oct 2025. `[SNIPPET/DOC]` — [Workspace Updates, Sep 2025](https://workspaceupdates.googleblog.com/2025/09/upcoming-change-to-drive-sharing.html)

**9. A shared contact list that fits how small firms work. Recurrence: Medium, with a paid market behind it.**
- Native domain shared contacts exist, for external contacts only, with an API, a Marketplace app or GCDS required to manage them. `[SNIPPET/DOC]` — [Google help](https://support.google.com/a/answer/9281635?hl=en). Community replies say "there are no labels in Domain Shared Contacts" and that these contacts cannot use addresses in your own domain. `[SNIPPET; the summary did not say if both come from this thread]` — [GAM group](https://groups.google.com/g/google-apps-manager/c/fbJUyPuypUE)

**10. Non-technical owners can break things in the console, and GAM is out of reach. Recurrence: Weak (one comment, one partner blog).**
- A former Workspace admin says the console is much friendlier than Microsoft's, but "it's still exceedingly easy for a non-technical person" following a walkthrough to foul up their environment. `[READ]` — [HN comment 42669422, Jan 2025](https://news.ycombinator.com/item?id=42669422)
- Dito warns GAM is powerful enough to do "extreme damage". `[SNIPPET, partner blog]` — [Dito](https://www.ditoweb.com/2021/03/using-open-source-google-apps-manager-to-administer-google-workspace/)

**11. Moving data in, or merging, without a usable tool. Recurrence: Weak in community, strong in docs.**
- An outside consultant for a customer with fewer than 100 users: "I'm stumped at the first hurdle - granting a migrator account access to a users personal Drive's". No replies. This is the only post in the sample that states an SMB size. `[READ]` — [GAM group, 29 Oct 2026](https://groups.google.com/g/google-apps-manager/c/BOwjQoQvpWE)
- Google "does not currently support merging multiple Google Workspace accounts", and the closest tool, Domain Transfer, comes through Professional Services with no rollback. `[SNIPPET/DOC]` — [Merge domains](https://support.google.com/a/answer/4417332?hl=en), [Domain Transfer](https://support.google.com/a/answer/10308275?hl=en). I found no first-hand complaint.
- Support-forum titles only, undated: `[TITLE]` [Conflicting account is created](https://support.google.com/a/thread/237895357/conflicting-account-is-created?hl=en), [Can I transfer emails from one account to another?](https://support.google.com/a/thread/237498750/can-i-transfer-emails-from-one-account-to-another?hl=en), [access old domain info with new domain](https://support.google.com/a/thread/237893779/i-have-created-a-new-domain-and-want-to-be-able-to-access-old-domain-info-with-new-domain?hl=en).

**12. Setup and billing dead ends on the forum (noted in passing; billing belongs to another researcher).**
- A featured thread on the phone verification error has 81 replies. `[TITLE]` — [Admin Community](https://support.google.com/a/thread/288032124/a-do-you-get-an-error-message-when-trying-to-verify-your-google-workspace-account-by-phone?hl=en). Others: [invoices for a Workspace I cannot access](https://support.google.com/a/thread/237430775/receiving-invoices-for-a-domain-and-workspace-i-cannot-access?hl=en), [double charged](https://support.google.com/a/thread/237128683/getting-double-charged-for-gsuite-workspace?hl=en), [charged for two licences](https://support.google.com/a/thread/237815148/new-user-why-am-i-being-charged-for-two-licenses-and-is-unable-to-change-to-one?hl=en). `[TITLE]`
- **Passing notes on other scopes:** price complaints appear above only as Gemini context. Offboarding and security were not researched here.

**Looked for and not confirmed from a first-hand admin (treat as unproven, not absent):**
- **Email signatures:** the market is large, but every source was a vendor or docs. Google's native option is one append footer, not per-person signatures. `[VENDOR]` — [Patronum](https://www.patronum.io/google-workspace-email-signature-management), [WiseStamp](https://www.wisestamp.com/google-workspace-signature-management/)
- **MSP multi-tenant work:** vendors only; Google's Partner Sales Console covers reseller tasks, and the governance gap is the vendor's claim. `[VENDOR]` — [Patronum, Mar 2026](https://www.patronum.io/managing-multiple-google-workspace-tenants-msp-guide)
- **Deliverability (SPF, DKIM, DMARC):** docs only. — [Google troubleshooting](https://support.google.com/a/answer/10032578?hl=en). One unanswered question on reporting spam: [GAM group, Oct 2026](https://groups.google.com/g/google-apps-manager/c/eq83RBYcIQA)
- **Room and calendar resources:** docs only, for example Room insights only counts structured resources. — [Google](https://support.google.com/a/answer/9025587?hl=en)
- **New-hire onboarding:** vendors only. — [admina](https://admina.moneyforward.com/us/blog/how-to-automate-google-workspace-onboarding), [BetterCloud](https://www.bettercloud.com/monitor/how-to-automate-google-workspace-administration/)

### Inferences
- A cheap candidate that may fit the current consent screen is **real external-sharing and Shared Drive exposure from Drive audit events**. The backend already holds `admin.reports.audit.readonly` (`backend/src/main/kotlin/com/licencereclaim/auth/OAuthScopes.kt`), and Drive log events are in the Reports family — [Google](https://support.google.com/a/answer/4579696). Audit events show what changed in the retained window, not a current ACL inventory. Confirm the exact API behaviour before promising anything.
- **Direct per-file or per-mailbox-settings reads need caution.** From memory, not verified here: `drive.metadata.readonly`, `gmail.settings.basic` and `gmail.settings.sharing` sit in Google's restricted tier. If so, ACL listings, per-person signatures and full delegate listings hit CLAUDE.md Rule 1 and are a budget decision. Check Google's scope tables first.
- **"What changed for my tenant this week" fits the existing weekly briefing** (pain 8), but it depends on being able to detect a rollout on a given tenant, which I did not test.
- **Continuity checks are a low-cost addition** (pain 2): only one super admin, no recent super-admin sign-in, admin contact on a departed user. The evidence is about the outcome, not about anyone asking for such a check.

### Gaps
- **Reddit, entirely.** A person with a browser should read the subreddits. Start with the two snapshot links above, then search each subreddit for "admin console", "GAM", "shared mailbox", "signatures" and "support".
- **Google Admin Community threads:** only the index was readable. Thread bodies returned titles, and the index shows no dates. Thread IDs around 237M look older than recent ones, which is a guess. The featured [Important Update Regarding the Google Workspace Admin Community](https://support.google.com/a/thread/406795113/important-update-regarding-the-google-workspace-admin-community?hl=en) has an unreadable body, so I cannot say whether the forum is changing. Someone should open it.
- **Spiceworks:** a restricted search returned nothing, so it is unrepresented.
- **Hacker News** yielded few admin comments. A multi-term search returned zero hits for groups, Shared Drives and shared mailboxes.
- **Size:** only one post states 5-300 users. Most posters give no headcount.

## Which tasks are tedious, manual or impossible in the Admin console, and which do they script with GAM or Apps Script?

### Takeaway
Community threads show GAM used mainly for fleet-wide reading and bulk changes, and they also show the reverse limit: where Google has no API, GAM cannot help either. Several questions from the last three weeks went unanswered or ended in multi-step workarounds, so this is still a live pain.

### Cited Findings
| Task | Console status as described | What people do | Evidence |
|---|---|---|---|
| Export Shared Drive members, roles, size | No export | Drive and Reports API script; GAM | `[READ]` [Dec 2025](https://discuss.google.dev/t/request-feature-bulk-export-of-shared-drive-metadata-creator-storage-limit-usage-permissions/295136) |
| See who truly has external access | Dashboard over-counts | GAM ACL script | `[SNIPPET]` [Admin Community guide](https://support.google.com/a/community-guide/349885635/how-can-i-see-which-drive-files-are-truly-shared-externally?hl=en-IE) |
| Remove a phishing doc from all "Shared with me" | Impossible by API or GAM | Users remove it; change sharing settings | `[READ]` [Oct 2026](https://groups.google.com/g/google-apps-manager/c/9gVcI0800kU) |
| List who can post to, or externally reach, each group | Per-group lookups | GAM CSV of `whoCanPostMessage` | `[READ]` [Feb 2023](https://groups.google.com/g/google-apps-manager/c/o4iKviuTb9k) |
| Bulk-change who can post | Not described as a console bulk action | `gam csv ... update group` | `[SNIPPET]` [GAM group](https://groups.google.com/g/google-apps-manager/c/kIA_v4LnnHo) |
| Forwarding report including filter-based forwards | No console report mentioned | Two-step GAM | `[READ]` [2022](https://groups.google.com/g/google-apps-manager/c/QnnCOfdLy68) |
| Delegate a mailbox to all members of a group | In 2022 it failed with "400 Invalid delegate" | CSV of members, one delegate each, with a cited limit of 10 delegators | `[READ]` [Apr 2022](https://groups.google.com/g/google-apps-manager/c/2J5ShgZD0v0) |
| Replace a static group everywhere with a dynamic one | No tool | GAM per-ACL work, private help | `[READ]` [Oct 2026](https://groups.google.com/g/google-apps-manager/c/RZJirJx7rZc) |
| Switch off every service for an OU | "You can't enable/disable Google Services... for an organizational unit" by API | One locked group per service, about 24 hours to propagate, then OU-level off | `[READ]` [4 Nov 2026](https://groups.google.com/g/google-apps-manager/c/UerYrcs2st4), poster a Senior Sysadmin at a company, single anecdote |
| Keep a company-wide recipient list current | Directory in "To" field removed | Dynamic group plus Apps Script | `[READ]` [Jun 2025](https://discuss.google.dev/t/directory-contacts/192156) |
| Grant a migrator account access to a user's My Drive | No answer given | Unresolved | `[READ]` [Oct 2026](https://groups.google.com/g/google-apps-manager/c/BOwjQoQvpWE) |

- GAM's reach ends where the APIs end: "GAM is not a complete replacement for the admin console." `[SNIPPET, partner blog]` — [Dito, 2021](https://www.ditoweb.com/2021/03/using-open-source-google-apps-manager-to-administer-google-workspace/)
- The tool-side alternative to a CLI is a spreadsheet: AdminSheet edits users, groups, OUs, ChromeOS devices and licences from one sheet, and positions itself as an alternative to GAM and OK Goldy. `[READ]` — [Marketplace listing, 143K+ installs, updated 18 Oct 2026](https://workspace.google.com/marketplace/app/adminsheet/41642477312)

### Inferences
- About half the rows above are read-only reports. A self-serve product that answers "show me the list" could remove the need for GAM on those, while bulk writes stay with GAM or would need the approval gate of Rule 8.
- GAM questions with no reply (delegation, migrator access, spam reporting) suggest even technical admins hit walls. Three unanswered posts is too small a sample to call a trend.

### Gaps
- I did not test any of these in a real console, so "no export" and "impossible" are posters' statements with their dates. The older rows may be out of date.
- The GAM group is not a sample of SMB admins. A count of task types across its full archive was not done.

## What do they say they would pay for, or already pay for?

### Takeaway
I found **no first-hand statement of willingness to pay** in what could be read. The available signal is what is on sale and installed, so it shows supply and vendor claims rather than admin intent.

### Cited Findings
- **Bulk admin in a sheet:** AdminSheet, free with paid features, 143K+ installs; prices are not on the page. `[READ]` — [Marketplace](https://workspace.google.com/marketplace/app/adminsheet/41642477312). Marketplace installs are not customers (CLAUDE.md §5 makes the same warning).
- **Shared contacts:** Shared Contacts for Gmail. Prices conflict: $2.49 to $2.99 per user per month — [Capterra](https://www.capterra.com/p/162216/Shared-Contacts-for-Gmail/pricing/); $0.99 to $2.59 — [TrustRadius](https://trustradius.com/products/shared-contacts-for-gmail/pricing); up to $6.99 — [SoftwareFinder](https://softwarefinder.com/collaboration-productivity-software/sharedcontactsforgmail). `[SNIPPET]` Check the vendor's page.
- **Shared inbox:** Hiver from about $19 to $55 per user per month by plan and source; sources disagree. `[SNIPPET]` — [Spendbase](https://spendbase.co/?p=4658), [Capterra SG](https://www.capterra.com.sg/software/142975/hiver)
- **Signatures:** Siggly, WiseStamp, Xink and CloudM all sell admin-driven signature management. `[VENDOR]` — [Siggly](https://workspace.google.com/marketplace/app/siggly_email_signature_manager/485065317326?hl=es), [WiseStamp](https://workspace.google.com/marketplace/app/wisestamp_email_signature_management_for/842844122024), [Xink](https://support.xink.io/support/solutions/articles/1000157767-manage-gmail-signatures-with-google-workspace-api), [CloudM](https://cloudm.io/product/email-signature-management). No current prices were captured.
- **Paid support add-ons:** a reseller lists paid tiers, as marketing. `[VENDOR, not read]` — [FOTC](https://fotc.com/?p=148015). The "pay a partner to reach Google" pattern is plausible, but I did not confirm it from admins.
- **Drive audit tools on the Marketplace:** Drive File Exposure Audit and Drive Guard. `[SNIPPET]` — [Drive File Exposure Audit](https://workspace.google.com/marketplace/app/drive_file_exposure_audit/176280440934?hl=ko), [Drive Guard](https://workspace.google.com/marketplace/app/drive_guard_by_8apps/102617626163?hl=ar). The search summary notes their listings ask for broad Drive access.

### Inferences
- Per-user pricing in these categories runs from about $1 to over $50 per month depending on the job, so these tools set a rough price range for a single-purpose helper. Prices conflict between sources, so treat this as an order of magnitude.
- Reddit is where "I'd pay for this" and "we pay for X" remarks most likely appear, so this question should stay open until someone reads it.

### Gaps
- No direct willingness-to-pay quote, no churn reasons and no budget figures from an SMB admin.
- Signature Satori and Gmelius prices were not found. The search returned no Signature Satori pricing.

## Which complaints are recent (2025-2026), and which are old and possibly fixed?

### Takeaway
Bulk Shared Drive reporting, support escalation and account lockout, group upkeep and migration were all voiced in 2025-26 and look live. Granular folder restrictions are fixed, shared mailboxes are being addressed in phases, and Gemini controls are improved but still uncertain for Business editions.

### Cited Findings
**Voiced recently, no fix seen**
- Shared Drive bulk export — [Dec 2025](https://discuss.google.dev/t/request-feature-bulk-export-of-shared-drive-metadata-creator-storage-limit-usage-permissions/295136)
- Lockout and support — [Apr 2026](https://zencapital.substack.com/p/sad-story-of-my-google-workspace), [Jul 2026](https://news.ycombinator.com/item?id=48875267)
- Upsell prompts in products — [Sep 2026](https://news.ycombinator.com/item?id=49533740)
- Static to dynamic group migration — [Oct 2026](https://groups.google.com/g/google-apps-manager/c/RZJirJx7rZc)
- Service control per OU — [Nov 2026](https://groups.google.com/g/google-apps-manager/c/UerYrcs2st4)
- Migrator access to My Drive — [Oct 2026](https://groups.google.com/g/google-apps-manager/c/BOwjQoQvpWE)
- Directory contacts in "To" — [Jun 2025](https://discuss.google.dev/t/directory-contacts/192156)

**Fixed or mostly fixed by Google**
- Restricting a subfolder inside a shared drive, raised on the community forum ([thread title only; the body could not be fetched and its date is unknown](https://www.googlecloudcommunity.com/gc/Workspace-Q-A/Granular-Graduated-Permissions-in-Shared-Drive-Folders/m-p/168851)): limited-access folders are generally available — [Workspace Updates, Feb 2025](https://workspaceupdates.googleblog.com/2025/02/updating-access-experience-in-google-drive.html). Do not pitch this as open.
- Sharing expiry on files and folders in shared drives: — [Workspace Updates, Nov 2025](https://workspaceupdates.googleblog.com/2025/11/set-sharing-expirations-files-and-folders.html)
- A group as a delegate: failed in [2022](https://groups.google.com/g/google-apps-manager/c/2J5ShgZD0v0), and Google's help now describes adding a group as a delegate, enabled per OU, with up to 1,000 unique delegates. `[SNIPPET/DOC]` — [Google help](https://support.google.com/a/answer/11946994?hl=en)

**Partly addressed**
- Shared mailboxes: the phased shared inbox above. Licence use is unresolved between one admin's claim and Google's silent page. — [Google help](https://knowledge.workspace.google.com/admin/users/create-a-shared-inbox?hl=en), [GAM group](https://groups.google.com/g/google-apps-manager/c/f61ES_cWXrc). This affects your existing shared-mailbox finding directly and should be tested on a real tenant.
- Gemini off switches: per-service controls are documented as self-service in the console, default on, with support not mentioned. But that page lists only Enterprise Standard and Plus and Education offerings, not Business. — [Google help, updated 26 Oct 2026](https://knowledge.workspace.google.com/admin/gemini/manage-access-to-gemini-features-in-workspace-services). A separate page covers Gemini app access. — [Google help](https://knowledge.workspace.google.com/admin/gemini/turn-google-apps-in-gemini-on-or-off). I did not confirm what a Business Standard admin sees today.

**Old, status unknown**
- Fleet reports for forwarding, delegates and aliases (threads from about 2022). Google may have added console reports since; nothing I saw says so either way.
- Group settings audit (2023 and earlier).
- Per-drive space by API (2021): the Dec 2025 reply suggests still not directly exposed, but that reply is a community answer.

### Inferences
- The recent complaints cluster around **visibility and control over what already exists**, rather than missing end-user features. That fits a reading-first agent, but the sample leans to technical admins, so this may partly reflect who posts on GAM.

### Gaps
- Dates are missing for most Admin Community items, so I cannot place them in time.
- I did not review the full Workspace Updates archive, so other items listed as open may have been fixed.
