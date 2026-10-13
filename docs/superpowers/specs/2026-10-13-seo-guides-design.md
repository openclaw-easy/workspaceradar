# SEO guide pages — design

*2026-10-13. Owner: "do everything as you recommend" (no review gates this time). Source for the
choice of pages: `docs/SEO-KEYWORDS.md` §5; source for indexing state: Search Console, 2026-10-13.*

## Why

The site has one page that can rank (the home page). The keyword research ranks the families
cost/pricing > license > unused, and none of the planned content pages exists. These three are the
first, in that order of value.

| Path | Lang | Targets (monthly, Keyword Planner) |
|---|---|---|
| `/google-workspace-pricing` | en-GB | google workspace pricing (10k–100k US), cost (1k–10k), cost per user (100–1k) |
| `/de/google-workspace-preise` | de | google workspace preise (1k–10k DE), kosten (100–1k DE) |
| `/unused-google-workspace-licenses` | en-GB | unused / inactive users / reduce licenses (10–100 each; weak SERP; our differentiator) |

**Not built, on purpose:** comparison pages naming competitors (G License Manager, Reach Seats).
Comparative claims about a named competitor are regulated in Germany (§ 6 UWG) and CLAUDE.md
Rule 7 forbids legal spend before the first customer. The Admin console comparison, which is
the objection buyers actually raise (CLAUDE.md §6.3), is a section of the unused-licenses guide.

## How

- **Server-rendered, no JavaScript**, like the legal pages: the content is in the HTML a crawler
  fetches. Markdown in `backend/src/main/resources/guides/`, rendered once at startup with the
  same commonmark setup (`LegalPage`'s escaping and URL sanitising), wrapped in `PublicPage`
  (canonical, description, og:, now also `lang` and `hreflang`).
- **Prices come from the product's own table.** `{{PRICE_TABLE}}` and the calculator read
  `pricing/google-workspace-list-prices.csv` through `ListPriceSeeder.parse`, newest row per SKU
  and plan. A price on a guide can never disagree with the price the product uses, and a re-capture
  updates both. The "as of" date shown is the newest row's `effective_from`. Unpriced editions
  (Enterprise, Frontline) say so; nothing is invented (Rule 3, Rule 9).
- **Calculator = a GET form**, answered by the server on the same URL
  (`?users=25&edition=standard&plan=annual&idle=3`): monthly and yearly cost, and what the idle
  seats cost. Bounded inputs (users 1–300, the Business cap; idle 0–users); anything else falls back
  to the empty form. Canonical stays the bare URL, so query variants don't compete. On an annual
  plan, the idle-seat figure is stated as "at renewal", never "this month" (CLAUDE.md §6.1).
- **Structured data:** one `Article` JSON-LD per guide (headline, description, dateModified,
  inLanguage, publisher). No `offers`, no ratings. The CSP already allows nothing inline but the
  hashed script; JSON-LD is not executed, so `script-src` is unaffected.
- **Discovery:** sitemap entries, `llms.txt` lines, a "Guides" nav on the home page (static copy and
  React, kept equal by `landing.test.tsx`) and in the `PublicPage` nav, `hreflang` en/de between the
  two pricing pages.

## Tests

Rendering from the real resources; every price on the page equals the CSV row; no unfilled `{{`;
calculator arithmetic and bounds, including the annual-plan wording; canonical/hreflang/lang per
page; every guide in the sitemap and `llms.txt`; home-page guide links equal in React and static
HTML.

## Decided while building

- The English guides spell "license" throughout (the search spelling); the app keeps "licence".
- The guides' CTA goes to the home page, not straight to Google's consent screen: the home page warns
  about Google's unverified-app screen first.
- Commonmark's URL sanitiser marks every link `rel="nofollow"`, which told crawlers not to follow
  our own internal links (on the legal pages too). Same-site links are now followed; external
  links keep `nofollow`.
