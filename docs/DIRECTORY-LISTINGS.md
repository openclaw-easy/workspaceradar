# Directory listings: copy to paste

Written 2026-11-10. One place for every third-party listing's text, so they all say the same true things. Facts come from
`backend/src/main/resources/llms/llms.txt` and `CLAUDE.md`; when those change, change this file and the listings with it.

**Rules for every listing**
- Never give the owner's phone number. A required phone field is a reason to skip the site.
- Never "read-only" any more: since 2026-10-31 the app releases a licence, or puts one back on undo, when the admin approves
  that specific proposal. The true promise is "changes nothing without your approval of that specific change".
- Never claim that no other product joins activity to cost (CLAUDE.md §5, not for publication).
- Never mention suspending users: suspensions are off in production (ruling 91).
- Prices: free scan every 30 days; WorkspaceRadar Paid €5 a month per domain up to 25 licensed users, €15 from 26 (€50 / €150
  a year). Paid can be bought by everyone once `BILLING_ENABLED` is on (from 2026-11-15, STATUS §1 item 4).
- Links: site https://workspaceradar.com/ · Marketplace https://workspace.google.com/marketplace/app/workspaceradar/914438602226
  · support https://workspaceradar.com/support · privacy https://workspaceradar.com/privacy · contact contact@workspaceradar.com
- Logo: `frontend/public/icon-512.png`. Screenshots: `~/Desktop/WorkspaceRadar-Marketplace/screenshots-2026-11-12/` (current set:
  Home, People, Security, Activity; 2560x1600, light, fake e2e.example domain, Flexible plan, two releases approved for
  Activity). Live on Capterra, Software Advice, GetApp and G2 since 2026-11-12, same captions as before. The older set (the
  Marketplace's, 2026-11-05) is still in the folder above; only the Google Workspace Marketplace listing still shows it.

## Shared copy

**Name:** WorkspaceRadar

**Tagline (≤ 60 characters):** Find the Google Workspace licences nobody uses

**Tagline (≤ 125 characters):** An AI agent for the Google Workspace admin: finds the licences nobody uses, prices each in euros, acts only on approval.

**Short description (≤ 300 characters):**
WorkspaceRadar finds the Google Workspace licences your organisation pays for and nobody uses, judged by real Gmail, Drive and
Chat activity rather than last sign-in, and shows what each costs in euros. It briefs you weekly and changes nothing without
your approval.

**Long description:**
WorkspaceRadar is an AI agent for the Google Workspace admin. Connect your domain with Google sign-in and the first scan shows,
in euros, what idle seats cost you: licences held by accounts with no Gmail, Drive or Chat activity for months, judged from
Google's Admin SDK Reports API rather than last sign-in alone. It also flags paid-but-unassigned licences, a Business edition
bigger than you need, shared mailboxes on paid seats, unused Gemini add-ons, and admins without 2-step verification.

Every saving is priced by the licence the seat actually holds and says when you can realise it: this month on a Flexible plan,
at renewal on an annual commitment.

The agent watches the domain with a weekly rescan, emails a briefing every Monday and proposes actions with their euro effect.
It changes nothing without your explicit approval of that specific change. On approval it releases the licence after a fresh
read of the seat, keeps Google's request and response, and can put the licence back for 14 days.

No email sign-up, no card, no sales call for the first number. Hosted in the EU (Ireland). Listed on the Google Workspace
Marketplace. Not affiliated with or endorsed by Google; Google Workspace is a trademark of Google LLC.

**Features (title: text):**
1. Idle seats by real activity: Gmail, Drive and Chat activity from Google's usage reports over 90 days, not last sign-in.
2. Priced per licence: every saving in euros by the edition the seat holds, realisable now (Flexible) or at renewal (annual).
3. Acts only on your approval: releases a licence only when you approve that change, logs Google's response, undo for 14 days.
4. Weekly briefing: a Monday email with the number, what changed and what the agent proposes.
5. More than idle seats: unassigned paid licences, an oversized plan, shared mailboxes on paid seats, unused Gemini add-ons.

**Pricing model:** Freemium. Free: one full scan every 30 days with every idle seat and its cost. Paid: €5/month per domain up to
25 licensed users, €15/month from 26 users (€50 / €150 a year).

**Categories (pick the closest the directory offers):** SaaS management · License management · IT asset management · Google
Workspace tools · Cost optimisation

**Platforms:** Web. **Company:** sole trader, Erlangen, Germany. **Founded:** 2026.

**Alternatives / competitors to name (only where the form asks):** BetterCloud, Patronum, CloudM, Zylo, GAT Labs.

**Limits (only where the form asks):** Google Workspace only, not Microsoft 365; a Google Workspace super admin connects it.

## Fixes to live listings (stale since 2026-10-31)

**SaaSHub** (https://www.saashub.com/workspaceradar, owner's account):
- Tagline: replace "…Read-only by design." with the 125-character tagline above.
- Description: replace "a read-only web app for Google Workspace administrators" with the long description's first paragraph,
  and delete "It never removes or changes a licence."
- Feature 3: title "Acts only on your approval", text as feature 3 above.
- Add the Marketplace link if the form has a field for it.

**Findly.tools** (https://findly.tools/workspaceradar):
- In "What it does", replace "Read-only: it never removes or changes a licence." with "Changes nothing without your approval:
  it releases a licence only when you approve that change, and can put it back for 14 days."

## Where to list (tracker, 2026-11-10)

Picked for reputation and fit with B2B software, free tier only (CLAUDE.md Rule 7), no social networks (Rule 6). DA is
Moz Domain Authority from memory, approximate and unverified; it orders the list, nothing more. A free tier can change:
check before you sign up. The owner creates each account (or signs in with Google); Claude fills the form from the copy above.
When a page goes public, add it to `sameAs` (frontend/index.html + Guide.SAME_AS).

| # | Site | ~DA | Why | Status |
|---|---|---|---|---|
| 1 | G2 (sell.g2.com) | 91 | The B2B review site AI answers cite most | **live and claimed** 2026-11-11: https://www.g2.com/products/workspaceradar/reviews (created from the Capterra approval; categories SaaS Management Platforms + Google Workspace Administration). Vendor admin: my.g2.com/workspaceradar, owner signed in as contact@workspaceradar.com (accepts G2's Master Service Agreement, owner's OK). Done: WorkspaceRadar logo (was ViralMint's), English, hosted; pricing Free / Paid ≤25 users €5 a month / Paid 26+ €15 a month (per domain, EUR); 13 features marked native, the rest not available (AI features off: AI is off in production); 4 Marketplace screenshots with captions; description replaced with the long description + feature list from this file (1,839 of 10,000 characters, via "Edit Description" on the admin view of the public page; G2's "Apply All Changes" for AI data prefilled from our website applied on the owner's OK, 2026-11-11; checked afterwards: description, pricing, features, logo, screenshots, language and the shared seller record all unchanged). Left as is on purpose: the seller record "ViralMint" (name, domain viralmint.net, description) is shared with ViralMint's G2 product, so editing it would change ViralMint too; moving WorkspaceRadar to its own seller needs a G2 support request (support.g2.com/s/contact-support-profile-edits). "Overview by Max Mustermann" on the public page comes from the G2 user's name: the owner's call. In sameAs, and a text link in the landing footer, since 2026-11-11 (no badge: 0 reviews, and a free profile's only badge, "Users Love Us", needs 20 at 4+ stars) |
| 2 | Capterra + GetApp + Software Advice (app.g2digitalmarkets.com) | 88–92 | One free vendor listing, three sites; also capterra.de | approved 2026-11-11 (owner's G2 Digital Markets account, beside ViralMint; category SaaS Management, 13 features). Capterra published; Software Advice and GetApp submitted for review 2026-11-11 (1–2 business days, email). Profile 90%: two paid plans + free version in EUR, per-channel descriptions (Capterra rewrote ours: "immediately" corrected to "from the next billing cycle"), 4 Marketplace screenshots with captions per channel, English only, company size 1–500. The portal rejects email addresses in descriptions. Add the Capterra URL to sameAs once found |
| 3 | SourceForge business software (sourceforge.net/software/vendors) | 93 | Free listing, syndicated to Slashdot's directory | requested 2026-11-10 (SaaS Management, logo + 978-character description), awaiting their review |
| 3b | SourceForge open-source project for the open-data repo | 93 | Imported from GitHub (code only, no auto-sync: re-import or push when the price CSV changes) | live 2026-11-10, https://sourceforge.net/projects/workspaceradar-open-data/ (CC BY, Business » Data Management) |
| 4 | Crunchbase (company profile) | 91 | Entity data many AI answers and data vendors read | live 2026-11-10, https://www.crunchbase.com/organization/workspaceradar, with logo, in sameAs |
| 4b | LinkedIn company page | 98 | Entity profile AI answers and data vendors read; no posting (Rule 6: a profile, not distribution) | live 2026-11-11, https://www.linkedin.com/company/workspaceradar/ (id 145430518, owner's account as admin; tagline cut to LinkedIn's 120 characters, long description as About, founded 2026, 0–1 employees, no location: the only address is the owner's home). In sameAs since 1ae9208 (live 2026-11-11) |
| 5 | TrustRadius (vendor portal) | 80 | B2B reviews, free vendor profile | **submitted 2026-11-11, pending TrustRadius approval** (vendor access was granted the same day despite the 10-employee rule). Vendor portal: Access Vendor Portal from trustradius.com (vendor.trustradius.com, legacy editor under /vendoradmin/products/PRODUCT_ID). Basic listing: SaaS Management + License Management + SaaS Spend Management, logo, long description (TrustRadius may edit it; the short description is theirs to write), 5 features, SaaS, English, free version + euro prices in the pricing notes (the "starting price" field has no currency, left empty), email + FAQ support, competitors BetterCloud / CloudM / Zylo, 4 captioned screenshots. Owner OK'd the editorial-edits checkbox. Gotcha: moving between sections of a new listing created a duplicate empty draft, deleted. Add the public URL to sameAs once approved |
| 6 | Trustpilot (business account) | 93 | Free company profile; reviews later from customers | **claimed and filled 2026-11-11**: https://www.trustpilot.com/review/workspaceradar.com (owner's Trustpilot Business account). Name corrected to "WorkspaceRadar" (was "Workspaceradar"), 400×300 logo, 226-word description from this file, primary category Software Company, contact contact@workspaceradar.com, Erlangen, Germany (no phone/street). Skipped on purpose: proof of identity (owner's ID), Google Business Profile (home address), bank account (paid). Changes show within ~20 minutes; the public page blocks automated browsers, so check it by hand. Add to sameAs once checked |
| 7 | OMR Reviews (omr.com/reviews) | 70 | The German B2B software review site; DE market | requested 2026-11-11 ("Suggest a software" form at omr.com/en/reviews/b2b/list-software: company WorkspaceRadar, 1–5 employees, contact@workspaceradar.com, no phone); OMR replies by email in a few business days, then the profile is filled from the copy above |
| 8 | Wellfound (company profile) | 90 | Startup entity profile | **company created 2026-11-11** (wellfound.com/company/workspaceradar; recruiter account on admin@workspaceradar.com, owner entered the emailed code; owner OK'd the Guidelines/Terms): name, logo and markets read from the site, pitch "AI agent that finds unused Google Workspace licences and prices each in euros", Erlangen, Germany, SaaS / AI-ML / IT Management, 1–10 employees, owner's role Founder. Job post "Founding Full-Stack Engineer (Kotlin + React, part-time)" **unpublished 2026-11-12 on the owner's word** (job 5035242, now a Wellfound draft; reason given: no longer hiring for this role; it also drew outsourcing-agency pitches to admin@). The product earns nothing yet (Stripe: EUR 0), so no hiring and no job posts. It had been posted as (Contractor, since Wellfound has no part-time type; remote only, anywhere; no visa; no salary or equity shown, so Wellfound flags "Missing salary"; skills Kotlin, Spring Boot, React.js, TypeScript, PostgreSQL; 3+ years); paid promotion declined. Still to check: whether the public page shows the owner as founder; rest of the company profile |
| 9 | SoftwareSuggest | 70 | Free listing, software comparison traffic | **submitted 2026-11-11, "Unapproved" until SoftwareSuggest reviews it (up to 3 business days)**. Vendor portal (softwaresuggest.com/vendorsportal, emailed-code login, owner signs in). Company profile: founded 2026, Freelancer, LinkedIn, no street address, no phone number. Software: logo (200 px copy), tagline (≤60 one), primary License Management + SaaS Management, 14 features from their list (only ones the app does), English, no API, no trial, free plan yes, mobile browser yes, AI-backed features **No** (Bedrock is off in production), email support, web app, cloud, startups + SMBs, monthly + yearly, competitors BetterCloud / Zylo / CloudM (Patronum not in their list); new short (222) + long description written for this site (they want unique text), 4 screenshots (limit 150 KB each), LinkedIn; pricing as one custom plan (their regular plans only take USD or INR and we never convert): "Free or from €5/mo" with the four tiers as features; 3 FAQs; category texts for both categories; paid banners skipped. Earlier note: the vendor portal (softwaresuggest.com/vendors) is a separate account from the buyer site; it signs in by an emailed code, and a new vendor registers with name, business email, organisation, phone, website and country. The owner registers or signs in, then Claude fills the listing |
| 10 | GoodFirms (software listing) | 75 | Free software listing | **submitted for review 2026-11-11** (myaccount.goodfirms.co, software profile PRODUCT_ID, 80%): vendor WorkspaceRadar, founded 2026, Erlangen (Bavaria, Germany; no street/phone), categories License Management 60% / IT Asset Management 40%, all countries, English, IT & Services, company sizes 1–500, proprietary, cloud, web, GDPR, LinkedIn; short (234) + long (924) descriptions; 2+2 features; logo (500 px copy: their limit is 500×500); 4 captioned screenshots; pricing/trial URL = homepage (no pricing page), Flat Rate, EUR, free version, no trial, monthly + annual, plan text; no open API, integration Google Workspace; email support Mon–Fri 09:00–17:00 CET to contact@workspaceradar.com (a default, owner can change), docs = /support + the unused-licences guide. GoodFirms emails when it is live |
| 11 | SaaSworthy | 55 | SaaS directory, free listing | **requested 2026-11-11**: free "Standard" listing via the sales-lead form (saasworthy.com/offerings → Get Free Listing), name and company "WorkspaceRadar", contact@workspaceradar.com, website, no outside funding; submitted. Their team builds the profile and will likely call or email; the vendor portal (separate emailed-code login) is where the profile is managed afterwards. Not live yet (/product/workspaceradar was 404) |
| 12 | Crozdesk | 55 | SaaS directory, free vendor listing | **submitted 2026-11-11, "Listing under review"** (Revleads vendor portal vendor.revleads.com/app/workspaceradar, emailed-link login; owner applied, then OK'd the Vendor/Privacy Policy box). Primary License Management + IT Management / System Administration / IT Discovery and Asset Management / Spend Management; short description from the application; new third-person in-depth description (their rule: unique, no URLs); 5 keywords; LinkedIn; Startups + SMEs; Web App; English; logo 640 px and 4 screenshots at 1600×1000 (their minimums 560 px / 1480×987; the cropper must be confirmed one image at a time or uploads get lost); features ticked from their list (Dashboard, Notifications, Google Apps Integration, Audit Trail, Inventory Tracking, Approval Workflows); 7 bullet points; pricing freemium: Free plan + "Paid, up to 25 users" + "Paid, 26+ users" with "Custom" price (the price field is USD only and says convert; we never convert) and the euro prices as plan features; 8 FAQs answered. No paid PPC/premium. Add the Crozdesk URL to sameAs once live |
| 13 | F6S (startup profile) | 78 | Startup database | **live 2026-11-11**: https://www.f6s.com/workspaceradar (company page from the owner's F6S account: tagline, long description, markets SaaS Management / SaaS License Management / Google Workspace Management / IT Cost Management, Erlangen, stage Users, not raising, not incorporated, LinkedIn, logo, 4 Marketplace screenshots; 70% strength). F6S lists the creator under "People" (Max Mustermann, founder/admin) and has no per-person hide, only stealth mode for the whole page: owner's call. ViralMint got its own page too: https://www.f6s.com/viralmint.net (f6s.com/viralmint is an unrelated viralmint.in agency). Add the WorkspaceRadar URL to sameAs with the next deploy |
| 14 | Uneed | 50 | Free launch queue | **scheduled 2026-11-11 for the free launch on 17 January 2027** (uneed.best/tool/workspaceradar). Category Business, Freemium, tags Analytics/Automation/Business, tagline "AI agent that finds unused Google Workspace licences and prices each in euros", long description, logo + og image + 2 screenshots. Rule: it needs an upvote score of 10 on launch day to stay published (20 for do-follow), else it drops back to a draft and can't rejoin the free line; owner chose the free line anyway. A free account holds one scheduled launch at a time, so ViralMint can only be added after 17 Jan 2027 (or with paid Pro) |
| 14b | Lifto (liftoapp.com) | ? | Free launch feed of founder demo reels, permanent product page | **submitted 2026-11-15, in review; free launch held for Tuesday 1 December 2026** (free days were full until then). page https://liftoapp.com/product/workspaceradar once approved. Filled by hand, not with their AI autofill: the 120-character tagline, a 653-character description, "Who is it for?" and "How does it work?" written for Lifto; categories AI, SaaS, Productivity; logo icon-512; horizontal picture carousel of the 4 screenshots from 2026-11-12; no store or social links. Paid launches ($29 / $79) and the AI demo film declined. Their do-follow link needs the "Featured on Lifto" badge on our site: not added (code change and deploy during the freeze, owner's call). Add to `sameAs` once live |
| 15 | BetaList | 70 | Free but slow queue; prefers pre-launch, may decline a live product | maybe |
| — | SaaSHub | 70 | Listed, approved 2026-10-25 | text fix submitted 2026-11-11 through the public "Suggest changes" form (tagline + long description from this file, LinkedIn page added, note explains the approval-based releases; contact@workspaceradar.com for the approval mail); awaits SaaSHub moderation |
| — | Findly.tools | 40 | Listed 2026-10-23 | live, text + banner stale. The listing belongs to a Findly account other than the owner's personal one (that one shows 0 tools on 2026-11-11): the owner signs in with the account that submitted it, or asks Findly via its contact page |
| — | AlternativeTo | 80 | Submitted 2026-10-16, normal queue; owner waits (card declined for the $9 priority review) | text fixed 2026-11-10 |
| — | Product Hunt | 91 | A community launch: owner's call under Rule 6 | ask owner |
| — | There's An AI For That, Futurepedia, Toolify | 50–70 | AI directories; submission is paid | skip (spend) |

## Work log 2026-11-11

Everything done on 2026-11-11, one line per site. Public URL first, then where it is edited. Details stay in the tracker
rows above; this is the overview with links.

**Live (public now)**

| Site | Public URL | Edited at | What was done |
|---|---|---|---|
| LinkedIn, WorkspaceRadar | https://www.linkedin.com/company/workspaceradar/ | LinkedIn page admin (owner's account; never link the admin URL) | Page created and polished: banner ("The AI agent for Google Workspace admins"), broader tagline (owner approved), About in sections with links, German About + tagline, "Visit website" button. No posts (owner's rule) |
| LinkedIn, ViralMint | https://www.linkedin.com/company/viralmint-net/ | same | Banner ("Open-source AI video studio"), About in sections with links, "Visit website" button. No posts |
| G2 | https://www.g2.com/products/workspaceradar/reviews | https://my.g2.com/workspaceradar/home | Claimed; logo, pricing (EUR), 13 features, 4 screenshots, long description, G2's AI prefill applied. Seller record still the shared "ViralMint" one (needs G2 support) |
| Capterra (+ GetApp, Software Advice in review) | https://www.capterra.com/p/10285715/WorkspaceRadar/ | https://app.g2digitalmarkets.com | Approved; profile 90%, EUR plans, screenshots per channel |
| F6S, WorkspaceRadar | https://www.f6s.com/workspaceradar | F6S, owner's account | Company page: tagline, description, markets, Erlangen, logo, 4 screenshots. Lists the owner under People |
| F6S, ViralMint | https://www.f6s.com/viralmint.net | same | Company page (f6s.com/viralmint is an unrelated agency) |
| Trustpilot | https://www.trustpilot.com/review/workspaceradar.com | https://businessapp.b2b.trustpilot.com | Claimed; name fixed to WorkspaceRadar, logo, 226-word description, category Software Company, contact email, Erlangen, Germany. Verification ticks skipped (ID, Google Business Profile, paid bank check) |
| Wellfound, company | https://wellfound.com/company/workspaceradar | https://wellfound.com/recruit/dashboard | Company created: pitch, logo, Erlangen, markets SaaS / AI-ML / IT Management, 1–10 employees. To check: whether the owner shows as founder |
| Wellfound, job post | job 5035242, "Founding Full-Stack Engineer (Kotlin + React, part-time)" | https://wellfound.com/recruit/jobs/5035242 | **Unpublished 2026-11-12** (owner: not hiring; now a draft). Was: Contractor, remote anywhere, no visa, no salary/equity shown, applicants to admin@workspaceradar.com. Paid promotion declined |
| Uneed | https://www.uneed.best/tool/workspaceradar | Uneed, owner's account | Scheduled for the free launch on 17 January 2027 (needs 10 upvotes that day). ViralMint only after that date |

**Submitted, waiting for the directory**

| Site | Edited at | Status |
|---|---|---|
| TrustRadius | https://vendor.trustradius.com (product PRODUCT_ID) | Pending TrustRadius approval |
| GoodFirms | https://myaccount.goodfirms.co | Software listing in review; GoodFirms emails when live |
| SoftwareSuggest | https://www.softwaresuggest.com/vendorsportal/index.php?r=software | "Unapproved", review up to 3 business days. Euro prices in one custom plan (their plans are USD/INR only) |
| Crozdesk (via Revleads) | https://vendor.revleads.com/app/workspaceradar/status | "Listing under review", edits still allowed. Paid plans show "Custom", euro prices as plan features |
| SaaSworthy | https://www.saasworthy.com/offerings (lead form) | Free listing requested; their team builds the profile and may call. Not live (saasworthy.com/product/workspaceradar was 404) |
| OMR Reviews | https://omr.com/en/reviews/b2b/list-software | Suggested; awaiting OMR |
| SaaSHub | https://www.saashub.com/workspaceradar | Text fix submitted via "Suggest changes"; awaiting moderation |
| SourceForge (business software) | https://sourceforge.net/software/vendors | Requested 2026-11-10; awaiting review |

**Still open**
- Findly (https://findly.tools/workspaceradar): text + banner stale; needs the Findly account that owns the listing. Its footer badge was removed 2026-11-12 (owner: "don't like it"); Findly's free tier requires the badge, so the listing may go, and its URL is still in sameAs.
- Uneed for ViralMint: after 17 January 2027 (one scheduled launch per free account).
- G2: a support request to give WorkspaceRadar its own seller record, if the owner wants it.
- Skipped on purpose: BetaList (prefers pre-launch), Product Hunt (owner's call under Rule 6), paid AI directories (spend).

**`sameAs` queue** (frontend/index.html + Guide.SAME_AS; next deploy, needs e2e and the owner's word):
- Done 2026-11-11: LinkedIn (1ae9208), G2 (also a footer text link, `REVIEW_LISTINGS` in frontend/src/lib/landing.ts).
- Now: https://www.f6s.com/workspaceradar, https://www.trustpilot.com/review/workspaceradar.com (owner to check the page first).
- Done 2026-11-12: Capterra (https://www.capterra.com/p/10285715/WorkspaceRadar/, also a footer text link). Its review link
  (reviews.capterra.com/products/new/13ee8216-…) now opens G2's review form with source_brand=capterra.
- Once public: TrustRadius, GoodFirms, SoftwareSuggest, Crozdesk, SaaSworthy, Wellfound (company page, if it
  doesn't show the owner as a person).

## New listings (owner creates the vendor accounts; free tiers only)

| Directory | Where | Notes |
|---|---|---|
| G2 | https://sell.g2.com (free "claim/add product") | Category "SaaS Management Platforms" or "License Management". Reviews there need real users. |
| Capterra, GetApp, Software Advice | https://digitalmarkets.gartner.com (one free vendor listing covers all three) | Free listing; paid clicks are optional and a spend decision. |
| AlternativeTo | https://alternativeto.net/my-submissions/ | Submitted 2026-10-16, still private (404) on 2026-11-10. When it goes public, check its text against this file. |

Every new listing: paste the shared copy, add the Marketplace link, then add the listing's URL to `sameAs` (frontend/index.html
and Guide.SAME_AS, pinned by landing.test.tsx and GuideTest) once its page is public.
