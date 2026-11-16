# SEO keyword research and domain choice

*Researched 2026-10-03. **Final decision (owner, 2026-10-05): `workspaceradar.com`, registered
2026-10-05** on Route 53, together with `workspace-radar.com` (to redirect to it). Both are on
account `123456789012`, with auto-renew and WHOIS privacy on. The product is **WorkspaceRadar**.*

*Status 2026-10-06: the site is **live at https://workspaceradar.com** (since 2026-10-05), and
`workspace-radar.com` 301-redirects to it. Shipped on the site: the brand (logo, favicons, share
image, robots.txt, sitemap; `747bf8f`) and the landing copy, FAQ, JSON-LD structured data and
`llms.txt` (`57534c1`). The trademark search below is still open.*

*2026-10-13: the first three §5 pages are live: `/google-workspace-pricing`, `/de/google-workspace-preise`
and `/unused-google-workspace-licenses` (design: `docs/superpowers/specs/2026-10-13-seo-guides-design.md`).
The guides use the US spelling "license" throughout, as searchers do; the app keeps "licence".*

*2026-11-03: nine guides are live (the seven from October plus the Archived User pair). The first
month of Search Console data, and what it changed, is in [SEO-REVIEW-2026-11-03.md](SEO-REVIEW-2026-11-03.md):
the pricing family is where the impressions are, as §2 predicted, but the page-one positions are
the long tail ("pricing ireland", "pricing euro", "archive user license cost"), not the head terms.*

*2026-11-10: eleven guides (built on branch `guide-gmail-for-business`, not deployed). Search Console's last
60 days showed 16 Gmail-for-business queries ("gmail for business pricing", "google email cost per user",
"gmail business kosten", "gmail geschäftskonto kosten") with 107 impressions and no click, all on
`/google-workspace-pricing` at positions 70 to 92. New pair `/gmail-for-business-pricing` and
`/de/gmail-business-kosten`, copying the Archived User pattern: one narrow question, prices from the
table, every Gmail fact cited to a Google page; the pricing guides' Gmail sections link to it.*

*2026-11-16: fifteen guides (built on branch `worktree-agent-a9be635b14cd69e80`, not deployed). New
keyword research with Bing Webmaster Tools, Google Trends and Search Console is in
[SEO-RESEARCH-2026-11-16.md](SEO-RESEARCH-2026-11-16.md): the admin-action family (remove a licence,
delete or suspend a user) and "google workspace security" chose four English guides; Trends shows no
German demand for them.*

*2026-11-16, second batch: eighteen guides. Google Workspace vs Gmail, Flexible vs annual plan, and Starter vs
Standard vs Plus, from Trends comparisons and SERP gaps; offboarding and 2-step verification dropped for lack of
demand ([SEO-RESEARCH-2026-11-16.md](SEO-RESEARCH-2026-11-16.md) §6).*

**How the name moved, 2026-10-03 to 2026-10-05**
1. **`licensecosts.com` was dropped:** its search volume is driver's licences, and the name
   doesn't say "Google Workspace" (below).
2. **`workspacecost.com`** was chosen, then reconsidered before buying: "cost" ties the brand to
   saving money only. Features beyond cost (security and account hygiene, AI/Gemini usage, audits,
   reports) wouldn't fit it.
3. **`workspacelens.com`** was next, then rejected: "Lens" is **Google Lens**, so "Workspace" +
   "Lens" reads like an official Google product. Google's
   [Marketplace branding guidelines](https://developers.google.com/workspace/marketplace/terms/branding)
   say "Don't use any Google trademarks or any confusingly similar marks as the name of your
   extension or company". That risks a rejected listing or a forced rename after launch.
4. **`workspaceradar.com`: chosen.**
   - It keeps "workspace", the closest legal signal.
   - "Radar" covers every planned feature (detecting idle licences, risky accounts, changes
     between weekly scans).
   - It isn't a Google mark.
   - A web search found no product called "Workspace Radar" (only "Coworker Radar" and
     Meltwater's "Radarly Workspaces").
   - **Watch:** "radar" can sound like watching *people*, which is sensitive in Germany (works
     councils). Keep the copy about licences and accounts, never about monitoring staff.
   - **Listing name form allowed by the guidelines:** "WorkspaceRadar — licence savings for
     Google Workspace™", with "Google Workspace™ is a trademark of Google LLC".
   - **Still to do:** an official trademark search on [TMview](https://www.tmdn.org/tmview/) and the
     [USPTO](https://tmsearch.uspto.gov/), classes 9 and 42.

**The analysis that led to "workspace" (written for `workspacecost.com`, still valid for the
first word)**
- The test that decided it: does an admin who sees the domain know it's about Google Workspace?
  `licensecosts.com` (the earlier pick) fails that test.
- **Correction:** the "license costs" volume (100–1k/mo, US) that made `licensecosts.com` look
  strong is mostly the wrong audience. Google's top results for it are driver's, business and
  professional licence pricing, not software.
- "Google", "G Suite" and "Google Workspace" are Google's trademarks and can't be in the domain.
  The plain word "workspace" is the closest legal option. Slack, Zoom and Microsoft use it too,
  and an app named "Workspace Audit" is already listed on Google's own Marketplace.
- It matches the largest relevant search family: "google workspace cost" (1k–10k/mo, US) and
  "google workspace pricing" (10k–100k/mo, US).
- **Risks accepted:**
  - Low-to-moderate trademark exposure. Mitigate with a visible "not affiliated with Google"
    line and an official trademark search ([TMview](https://www.tmdn.org/tmview/) and the
    [USPTO](https://tmsearch.uspto.gov/), classes 9 and 42) before or right after buying. A web
    search on 2026-10-03 found no product called "WorkspaceCost".
  - "workspace cost" can also mean coworking-desk prices; page titles disambiguate this on the
    search results page.
- Other free "workspace" names on 2026-10-03: workspacecosts.com, workspaceseats.com,
  workspacelicense.com, workspacelicensing.com, workspacespend.com.

**Why this exists.** We need a domain, and the site's traffic will come from search (CLAUDE.md
Rule 6: SEO/GEO and Marketplace only). This file records what people actually search for, so the
domain and the first content pages are chosen from data, not guesses.

**One caveat first.** A domain name brings almost no search traffic on its own. Google stopped
favouring exact-match domains in 2012. Traffic comes from pages that answer the query. The domain
matters for recall, click-through and not boxing the product in (Microsoft 365, Slack and Zoom
later), so it should contain words from the strongest keyword family, but it won't rank anything
by itself.

---

## 1. Data source

- **Google Ads Keyword Planner**, the owner's account, "Get search volume and forecasts".
  - Google Search only.
  - Average monthly searches, **Sept 2025 – Aug 2026**.
  - Run separately for **United States** and **Germany**.
  - The account has no billing set up, so Google shows **ranges** (10–100, 100–1k, 1k–10k, …), not
    exact numbers. "—" means too little volume to report.
  - Google merges close variants, so "software licence management" also counts "license".
  - The run left a saved keyword plan, "Plan from Oct 3, 2026", in the Ads account: a list only,
    no campaign, no spend. It can be deleted.
- **Earlier free-tool pass** (same day, coarser): Ahrefs free keyword generator (buckets),
  seodata.dev (cached Google Ads figures, US), Google Trends (relative index). Used only where
  Keyword Planner has no figure, and labelled.

## 2. Volumes by keyword family

### Cost / pricing: the biggest family

| Keyword | US | DE |
|---|---|---|
| google workspace pricing | **10k–100k** | 1k–10k |
| google workspace cost | **1k–10k** | 10–100 |
| how much does google workspace cost | **1k–10k** | 10–100 |
| google workspace cost per user | 100–1k | 10–100 |
| google workspace preise | 10–100 | **1k–10k** |
| google workspace kosten | 10–100 | **100–1k** |
| license costs | **100–1k** | 10–100 |
| google workspace license cost | 10–100 | 10–100 |
| saas cost, saas cost optimization | 10–100 | 10–100 |
| reduce google workspace cost | 10–100 | — |

### License: second strongest

| Keyword | US | DE |
|---|---|---|
| google workspace license | 100–1k | 10–100 |
| license management | 100–1k | 10–100 |
| license management software | 100–1k | 10–100 |
| software licence management (license variant merged) | 100–1k | 10–100 |
| license audit | 100–1k | 10–100 |
| lizenzmanagement | 10–100 | **100–1k** |
| lizenzmanagement software | 10–100 | **100–1k** |
| google workspace licence | 10–100 | 10–100 |
| google workspace license management | 10–100 | 10–100 |
| licence management | 10–100 | 10–100 |
| license optimization, software license optimization | 10–100 | 10–100 |
| google workspace lizenzen | 0–10 | 10–100 |

**License vs licence:** searches use the US spelling, even in the UK. Google Trends, 5-year
average, worldwide: "software license" 18 vs "software licence" 3; UK only, 25 vs 11. Ahrefs found
no UK keywords for "licence management" and 573 for "license management". Use **"license"** in the
domain and in headings; "licence" is fine in UK/EU body text.

### SaaS: as strong as license, and the most valuable to advertisers

| Keyword | US | DE | US top-of-page bid |
|---|---|---|---|
| saas licenses | **100–1k** | 10–100 | — |
| saas management | 100–1k | 10–100 | — |
| saas management platform | 100–1k | 10–100 | €44–195 |
| saas license management | 10–100 | 10–100 | — |
| saas lizenzmanagement | 10–100 | 10–100 | — |

### Spend: small volume, very high bids

| Keyword | US | DE | US top-of-page bid |
|---|---|---|---|
| saas spend | 10–100 | 10–100 | €32–203 |
| saas spend management | 10–100 | 10–100 | €49–151 |
| software spend | 10–100 | 10–100 | — |
| it spend management | 10–100 | 10–100 | — |
| **license spend** | **—** | **—** | — |

### Seat: weak

| Keyword | US | DE |
|---|---|---|
| google workspace seats | 10–100 | 10–100 |
| saas seats | 10–100 | 10–100 |
| seat management | 10–100 | 10–100 |
| unused seats | — | — |

### Unused / idle / wasted: almost no demand

| Keyword | US | DE |
|---|---|---|
| unused licenses | 10–100 | 10–100 |
| unused software licenses | 10–100 | 10–100 |
| unused google workspace licenses | — | — |
| idle licenses, wasted licenses | — | — |
| unused saas, wasted saas spend | — | — |
| unused microsoft 365 licenses | — | — |
| ungenutzte lizenzen | — | — |

### Other

| Keyword | US | DE |
|---|---|---|
| inactive users | 10–100 | 10–100 |
| google workspace inactive users | — | — |
| microsoft 365 license optimization | 10–100 | 10–100 |
| microsoft 365 inactive users | 10–100 | 0–10 |
| reduce google workspace licenses | 10–100 | — |

"g suite" still had about 33,100 US searches against "google workspace" at 246,000 (seodata.dev,
2026), and is falling. Mention "formerly G Suite" on pages; keep it out of the domain.

**Ranking of families: cost > license ≈ SaaS > spend > seat ≈ unused/wasted.**

## 3. Who ranks today

From Google results (gl=us) on 2026-10-03, possibly localised.

| Query | Top results |
|---|---|
| saas management platform | Gartner, Reddit, BetterCloud, Zylo, FinQuery |
| saas spend management | Zylo, FullStory, BetterCloud, SpendHound, 1Password |
| license management software | Reddit, Capterra, OpenLM, SolarWinds, Zluri |
| unused google workspace licenses | Google Help, Reddit, monitorworkspace.com, Revolgy, Zenphi (Reach Seats #9) |
| google workspace license management | Google docs, G License Manager listing, Zylo, Torii, CloudFuze |
| google workspace inactive users | Google Help, Google forum, YouTube, Torii, Reddit |
| reduce google workspace cost | Google Help, a small vendor blog, Google forum, GAT Labs |

The broad SaaS terms belong to funded platforms and Gartner. The Google Workspace terms are held
by Google's own docs, forums and thin vendor blogs, which a small new site can beat.

## 4. Domain shortlist

All checked 2026-10-03 via Route 53 Domains (`check-domain-availability`, read-only; nothing
registered) and the registries (Verisign RDAP, DENIC whois). Route 53 prices per year:
`.com` $16, `.app` $20, `.co` $38, `.io` $71.

**`.com` only (owner's decision, 2026-10-03).** German search volume is too low to justify a
`.de` domain. Germany is served, if at all, by German pages on the `.com` domain.

**Brand rules for any name** (as written 2026-10-03; the plain word "workspace" was accepted
later, see the top of this file):
- No "Google", "Workspace" or "G Suite": Google's trademark rules forbid it, and it would tie the
  brand to one vendor.
- Run a trademark search on [TMview](https://www.tmdn.org/tmview/) (EUIPO and DPMA) before
  buying.

| Domain | Available | Fit with the data |
|---|---|---|
| licensecosts.com (superseded: "license costs" searches are mostly driver's and business licences) | ✅ | Was the first pick. Combines the two strongest families on paper. "license costs" is 100–1k/mo in the US, and it matches the cost/pricing pages (1k–100k/mo). Covers Microsoft 365, Slack and so on later. Risk: can read as a price-list site, which suits the content plan. |
| **saaslicenses.com** | ✅ | Runner-up. "saas licenses" is 100–1k/mo in the US, the broadest scope. Generic, and could be mistaken for a licence reseller. |
| licensespend.com | ✅ | Reads well and "spend" attracts high bids, but the phrase "license spend" has no measurable volume. Was the first pick before the Keyword Planner data. |
| wastedlicenses.com, idlelicenses.com, unusedsaas.com | ✅ | Names the problem, but the words have ~no search demand, and the scope (waste only) is narrow. |
| saasseats.com, idleseats.io, seataudit.io | ✅ | "seat" is weak in the data. Dropped. |
| seatscan.com, seataudit.com, licensecost.com, saascost(s).com | ❌ taken | |

## 5. Content plan the data points to

In order of value for a new site:

1. **Google Workspace cost calculator / pricing guide (EN).** "google workspace pricing" (10k–100k
   US), "google workspace cost" and "how much does google workspace cost" (1k–10k each), "cost per
   user" (100–1k). This is the largest audience, close to a buying decision, and the savings tool
   is the natural next step.
2. **German pricing pages:** "google workspace preise" (1k–10k DE) and "kosten" (100–1k DE). Rated
   easy in Ahrefs, and Germany is the first market.
3. **"license costs" / "license management" guides (EN)** and **"Lizenzmanagement" (DE, 100–1k
   each)**: broad, a bridge into the multi-SaaS future.
4. **Unused licences and inactive users guides:** low volume (10–100 or —), but the exact problem
   the product solves, against weak results, and the place to explain activity data versus
   last-login (the product's differentiator).
5. Later: "saas licenses", "saas management platform" (100–1k, bids up to €195), Microsoft 365
   long-tail.

Skip "google workspace audit": those searchers want audit logs, not licence audits (Ahrefs).

## Sources

- Google Ads Keyword Planner, owner's account, 2026-10-03 (US and Germany, Sept 2025 – Aug 2026).
- [Ahrefs free keyword generator](https://ahrefs.com/keyword-generator/) (US, GB, DE buckets).
- seodata.dev:
  - [g suite](https://www.seodata.dev/keyword/g-suite)
  - [saas spend management](https://www.seodata.dev/keyword/saas-spend-management)
  - [license management software](https://www.seodata.dev/keyword/license-management-software)
- Google Trends:
  - [license vs licence, worldwide](https://trends.google.com/trends/explore?date=today%205-y&q=software%20license,software%20licence,license%20management,licence%20management)
  - [license vs licence, UK](https://trends.google.com/trends/explore?date=today%205-y&geo=GB&q=software%20license,software%20licence,license%20management,licence%20management)
- Route 53 Domains `check-domain-availability` and `list-prices`, Verisign RDAP, DENIC whois
  (2026-10-03).
