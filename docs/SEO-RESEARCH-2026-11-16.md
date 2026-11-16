# Keyword research, 2026-11-16, and the pages it chose

*Sources: Search Console API (`sc-domain:workspaceradar.com`, `dataState: all`, 2026-10-05 to 2026-11-16 and
2026-11-04 to 2026-11-16), Bing Webmaster Tools (Search Performance, Keyword Research, Site Explorer, Sitemaps,
AI Performance; read only, nothing submitted), Google Trends (the new Explore page, past 12 months, worldwide
and Germany), and SERP checks by web search. Earlier plans: [SEO-KEYWORDS.md](SEO-KEYWORDS.md),
[SEO-REVIEW-2026-11-03.md](SEO-REVIEW-2026-11-03.md).*

## 0. Verdict

The site's demand splits in two. **Pricing** brings the impressions (the EN pricing page is ~700
impressions at position ~45 in the last 13 days) but sits far below page one for head terms. **Admin
actions** are where the site already ranks: the Archived User guide is at position ~7 with ~1,000
impressions, and Bing ranks the licence-management guide at positions 3 to 9 for a dozen "remove a
licence" queries. The admin-action family is close to the product and has weak results (Google's own
help pages and thin vendor posts), so the new pages extend it: removing a licence, deleting a user,
suspended users, and a security checklist. Four English pages; no German twins, because Trends shows no
German demand for any of these topics.

## 1. Evidence

### Search Console (Google)

| Page | Impr. 4–16 Nov | Clicks | Position |
|---|---|---|---|
| `/google-workspace-archived-user-license` | 1,085 | 4 | 7.2 |
| `/google-workspace-pricing` | 708 | 0 | 45.5 |
| `/de/google-workspace-preise` | 388 | 0 | 23.6 |
| `/google-workspace-license-management` | 174 | 1 | 17.3 |
| `/de/gmail-business-kosten` | 118 | 0 | 31.4 |
| `/unused-google-workspace-licenses` | 78 | 0 | 13.8 |
| `/de/google-workspace-archivierte-nutzer-lizenz` | 59 | 1 | 5.3 |

- The Archived User cluster is the one with page-one positions: "google workspace archived user license
  cost" (pos 6.5), "do you pay for archived users in google workspace" (4.0), "google workspace archive
  user cost" (5.4), plus SKU-name queries such as "google workspace business standard - archived user"
  (8.8). Most of that page's impressions are anonymised long-tail queries. The billing *question*
  ("do you pay for…", "is it charged") is what people ask; the new suspended-user page answers the same
  question for suspension.
- Admin-action queries already reaching other pages: "google workspace reduce licenses" (pos 10),
  "google workspace remove license" (10), "annual payment plan" (13), on the licence-management guide.
- Pricing head terms stay at positions 70–90 ("google workspace pricing" 184 impressions, pos 75;
  "google workspace cost" 97, pos 81); the page wins only "pricing ireland/euro/europe" (pos 6–8).
  Nothing in this round changes that; a title rewrite cannot move a page from position 75.
- About half of the DE pricing and DE Gmail impressions are still Google Business Profile queries
  ("google business kosten", "my business google kosten"); leave them, as decided on 2026-11-03.

### Bing Webmaster Tools

- **Search Performance, last 30 days:** 119 impressions, 0 clicks, but at good positions. Only two
  guides earn them: `/de/google-workspace-preise` (82 impressions, pos 5.3) and
  `/google-workspace-license-management` (36, pos 5.5).
- **The licence-removal cluster** (all on the licence-management guide): "google workspace remove
  license from user" (pos 8), "how do i remove licenses in google workspace" (6), "how to remove license
  from google workspace" (5), "how to unassign licenses google workspace" (5), "google workspace remove
  license and keep the user" (3), "disable automatic licensing google workspace" (7), "how do i remove
  licenses from google workspace if assignment is based on auto licensing" (9), "delete a google
  workspace license and user" (3), "google workspace reduce licenses" (5), "google workspace delete user
  license reassign new user" (5), "google auto assign license" (7), "assign a licence in google
  workspace admin" (6). One impression each, but a dozen distinct phrasings of one task.
- **German pricing:** "google workspace kosten" (23 impressions, pos 6.1), "google workspace preise" (9,
  pos 5.2), "google workspace preise 2026" (pos 3).
- **AI Performance (Copilot):** 80 citations since 4 November; the cited grounding queries are "google
  workspace preise" (35 citations, 29% citation share) and "google workspace kosten" (30, 21%). The DE
  pricing page is the site's AI-visible page.
- **Index:** Site Explorer lists only 3 indexed URLs and 3 excluded; the sitemap (16 URLs) was read
  successfully on 8 November. Bing still indexes almost nothing of the site (see §4).
- **Keyword Research:** "google workspace pricing" 5K impressions in 3 months (US 1.9K, India 707,
  UK 356, Canada 212); related "google workspace business starter" 1.8K, "business standard" 1.6K,
  "plans" 765, "cost" 644, "how much is google workspace" 553. "google workspace license" and
  "google workspace archive user" have too little Bing data to show. Bing rate-limited the tool after
  three queries, so the admin terms were checked in Trends instead.
- **Recommendations:** "No pages found" (nothing flagged).

### Google Trends (new Explore page, past 12 months)

| Comparison (worldwide) | Average interest |
|---|---|
| delete user / suspend user / archive user / remove license (each "google workspace …") | 40 / 10 / 6 / 3 |
| pricing / security / delete user / super admin / 2 step verification | 54 / 30 / 1 / 2 / 0 |

| Germany | Average interest |
|---|---|
| google workspace kosten / preise / kostenlos / lizenz / nutzer löschen | 13 / 8 / 0 / 0 / 0 |

- "google workspace delete user" is about 7 times "archive user"; "suspend user" nearly twice. The
  archive page already performs, so the bigger neighbours are worth a page each.
- "google workspace security" is over half of "google workspace pricing": the biggest admin-intent
  topic after pricing, and the scan already covers its core checks.
- Rising across "google workspace security" and "google workspace license": **"google workspace vs
  gmail" (+200% to +250%)**, "what is google workspace" (+80%). Answered with a new question on the
  Gmail guide.
- Germany: only the pricing terms register. No German twin is justified for the new pages.

### SERP checks

- **remove a license:** Google's "Assign, remove, and reassign licenses", Torii, community threads.
  None answers the three things the Bing queries ask together: the missing Remove option (automatic
  licensing), keeping the account (Cloud Identity Free), and when the bill drops.
- **delete user:** Google's "Delete or remove a user", reseller help pages. Gap: the data/licence/bill
  consequences in one table, with the delete-archive-suspend choice and an offboarding routine.
- **suspended user billing:** Google's "Suspend a user temporarily", vendor posts. Gap: the cost per
  edition, from the price table.
- **security checklist:** Google's two checklists and admin best practices, vendor blogs. Google's
  small-business checklist gives no Admin console paths; the gap is the "where to check and where to
  fix" for each item, with the Accounts report as the one place to look.

## 2. Pages built

| Path | Target queries | Evidence |
|---|---|---|
| `/google-workspace-remove-license` | remove license from user, unassign, keep the user, automatic licensing blocks removal, reduce licenses | Bing: 12 queries at pos 3–9 on the licence-management guide; GSC "remove license"/"reduce licenses" pos 10 |
| `/google-workspace-delete-user` | google workspace delete user, what happens when you delete a user, offboarding | Trends: 7× "archive user", whose page is our best |
| `/google-workspace-suspended-user` | suspended user billing, is a suspended user charged, suspend vs archive | Trends: ~2× "archive user"; GSC billing-question phrasing on the archive cluster; the scan lists suspended accounts that still cost |
| `/google-workspace-security-checklist` | google workspace security checklist, 2SV for admins, super admin, forwarding | Trends: "security" at over half of "pricing"; the scan reports these exact gaps |

All four: TechArticle, English only (no hreflang), answer in the first paragraph, every fact about
Google's behaviour linked to Google's Admin Help or Google Cloud/Admin SDK documentation, every price a
`{{PRICE}}`/`{{COST}}` placeholder, product claims limited to what the code does (`FindingProducers`,
`HygieneEngine`, `ForwardingStage`; releases only licences; undo 14 days; refused while automatic
licensing is on). No competitor claims, no third-party prices.

## 3. On-page changes to existing guides

- **Licence management (EN):** links the removal guide where the Admin console steps are, and the
  suspended and delete guides in the suspend/archive/delete answer. It keeps its Bing positions; the
  removal guide is the precise answer it hands on to.
- **Unused licences (EN):** links the three new guides from the "four kinds" and "what to do" lists.
- **Pricing (EN):** the suspended-users answer links the suspended guide.
- **Gmail for business (EN):** new question "What is the difference between Google Workspace and
  Gmail?" (Trends rising +200%).
- Nav (every public page's footer), the home page's guide list (`landing.ts` and `index.html`),
  `llms.txt`; the sitemap and `llms-full.txt` are generated.
- Not touched: the Archived User guide and `Guide.kt` (the main session changed them, be19291).

## 4. Not done, and why

- **German twins** of the new pages: Trends shows 0 for "lizenz" and "nutzer löschen" in Germany.
  Revisit if the DE admin pages (licence management pos 8, unused licences pos 11) start drawing
  German admin queries.
- **Gemini add-on cost page:** "gemini google workspace" is high demand, but what Google sells changes
  quickly and the price table has no Gemini SKU (Rule 3). Needs a price source first.
- **"google workspace audit":** still mostly audit-log intent (as in October); covered by the security
  checklist's audit-log check rather than a page of its own.
- **Pricing head terms:** no change; the page is at position 45–80 for them and needs links from
  outside, not a rewrite.
- **Bing indexing:** 3 URLs indexed of 16. Once these pages are deployed, submit them (and the
  sitemap) in Bing's URL Submission; nothing was submitted today because the URLs don't exist yet.

## 5. After deploy

Request indexing in Search Console, and submit in Bing, for:

- https://workspaceradar.com/google-workspace-remove-license
- https://workspaceradar.com/google-workspace-delete-user
- https://workspaceradar.com/google-workspace-suspended-user
- https://workspaceradar.com/google-workspace-security-checklist
- https://workspaceradar.com/google-workspace-license-management (links changed)
- https://workspaceradar.com/unused-google-workspace-licenses (links changed)
- https://workspaceradar.com/gmail-for-business-pricing (new question)

Check in three weeks: whether the Bing removal queries move to the removal guide; whether "suspended
user" and "delete user" queries appear in Search Console at all; the security checklist's first
positions.
