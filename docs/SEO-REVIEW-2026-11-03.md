# Search Console review, 2026-11-03, and what it changed

*The first review with a month of data (the 2026-10-23 review the owner planned was folded into this
one). Source: Search Console API, property `sc-domain:workspaceradar.com`, `dataState: all`,
2026-10-05 to 2026-11-03; the last two days are provisional. Script: the `gsc.py` recipe in the
owner's notes. Keyword plan: [SEO-KEYWORDS.md](SEO-KEYWORDS.md). Previous audit:
[SEO-GEO-AUDIT-2026-10-16.md](SEO-GEO-AUDIT-2026-10-16.md).*

## 0. Verdict

Google has indexed 13 of the 14 sitemap URLs and is showing the guides more every week: impressions
grew 3.6 times from the first half of the window to the second, and the average position moved from
57 to 33. Clicks have not followed yet (5 in a month, 4 of them in the second half). That is the
normal shape for a site five weeks old: nothing ranks on page one for a head term, and the few
page-one positions are long-tail. The job now is to turn impressions already there into page-one
positions by answering the questions those impressions ask, which the pages mostly did not.

| | 2026-10-05 to 10-19 | 2026-10-20 to 11-03 |
|---|---|---|
| Impressions | 376 | 1,370 |
| Clicks | 1 | 4 |
| Average position | 57.0 | 33.5 |

Both halves are 15 days; the second ends on a provisional day.

## 1. Where the impressions are

| Page | Impressions | Clicks | Position |
|---|---|---|---|
| `/google-workspace-pricing` | 932 | 4 | 50.7 |
| `/de/google-workspace-preise` | 399 | 0 | 33.8 |
| `/google-workspace-license-management` | 218 | 0 | 18.3 |
| `/unused-google-workspace-licenses` | 93 | 1 | 16.2 |
| `/microsoft-365-license-optimization` | 62 | 0 | 27.1 |
| `/de/google-workspace-lizenzmanagement` | 30 | 0 | 8.8 |
| `/de/ungenutzte-google-workspace-lizenzen` | 23 | 0 | 17.6 |
| `/` | 6 | 0 | 11.8 |
| legal pages together | 15 | 0 | |

Desktop is 88% of impressions. Countries: Germany 380, UK 256, Ireland 132, Netherlands 62,
Switzerland 50, Austria 39, then a long tail of 90 more.

## 2. What the queries say

**The English pricing page draws head terms it cannot yet rank for.** "google workspace pricing"
(117 impressions, position 72), "google workspace cost" (66, position 81), "google workspace price"
(34, position 46). It is on page one only where the query names the currency or the country:
"google workspace pricing ireland" (position 7.8), "google workspace pricing euro" (6.8), "in euro"
(5.3). Those are the page's real niche today, and the new "Ireland, UK, US" answer leans into it.

**Two question families it did not answer.** "google email cost per user", "gmail for business
pricing", "gmail pricing", "gmail workspace pricing", "gmail business account pricing" together are
about 50 impressions at positions 64 to 92: searchers who think of the product as business Gmail.
And on the German page the literal query "was kostet google workspace pro monat für mein team mit
10 mitarbeitern und welches paket sollte ich wählen?" appeared at position 6.4, next to "google
workspace business starter kosten" and "business standard kosten": people want the figure for a
team, not per user. Both now have a section (§4).

**One query with no page, on three pages.** "google workspace archive user license cost" and its
variants: 14 impressions on the licence-management page (position 70), 10 on the unused-licences
page (76), 6 on the pricing page (62). Each page mentions the Archived User licence in a sentence;
none explains it. The audit's first "new page after the review" was exactly this, and now the data
agrees. Built today (§4).

**German pricing: half the impressions are the wrong product.** About 190 of 399 impressions on
`/de/google-workspace-preise` are Google Business Profile queries ("google business kosten",
"brancheneintrag kosten", "eintrag kosten", "my business kosten", "kostet google business etwas"),
at positions 55 to 90. The disambiguation paragraph added on 2026-10-16 is right to be there and
should not be made stronger: those searchers will never convert, and the impressions cost nothing.
The real German intent is closer than the English: "google workspace preise" at 27.6, "google
workspace kosten" 28.6, "was kostet google workspace" 27.1, "google workspace lizenzen" 18.7.

**"google workspace lizenzen" lands on the wrong page.** 21 impressions at position 18, split
between the DE pricing page (13), the DE unused-licences page (7) and the DE licence-management page
(3), which is the page that should hold it. Its title now leads with "Google Workspace Lizenzen";
the H1 keeps "Lizenzmanagement", the planned keyword (§4).

**Other languages.** Polish "google workspace cena" (42 impressions, position 54) on the English
page, more than Dutch (about 10 across "prijzen", "prijs", "hoeveel kost", "wat kost"), Nordic
("priser", "pris", "hinta") about 14, French "prix" 3. Google's Polish page prices in złoty, so a
Polish page could not reuse the euro table (Rule 3) and is not built. A Dutch page stays an option
if the Dutch impressions grow; the audit's condition ("if they persist") is met only weakly.

**Noise to ignore.** "uppingham google workspace plans" and "rutland google workspace plans" (21
impressions) are a UK school's intranet queries; "pricing google rcs" (14) is RCS messaging.

## 3. Index and crawl

- 13 of 14 sitemap URLs "Submitted and indexed". `/support` is "Discovered, currently not
  indexed", never crawled, despite the request on 2026-11-02; it is a low-value page and can wait.
- The guides were last crawled 2026-10-31 to 11-03, except `/de/google-workspace-lizenzmanagement`
  (2026-10-13); its title change should prompt a recrawl, and the sitemap's `lastmod` moves with it.
- Sitemap last downloaded 2026-10-31, no errors. Google's "indexed: 0" in the sitemap report lags
  the URL inspection and is not a problem.
- Bing: checked the same evening in Bing Webmaster Tools, still 0 pages indexed, and the cause was
  ours (robots.txt blocked the session call that the rendered start page needs): §7.

## 4. What changed today (code, on `master`)

1. **New guide pair: the Archived User licence.** `/google-workspace-archived-user-license` and
   `/de/google-workspace-archivierte-nutzer-lizenz`, TechArticle, hreflang between them. They state
   that Google publishes no price (checked on Google's pricing page and both Admin Help pages),
   where the admin's own price appears on each plan, which editions can archive, what an archived
   account keeps and loses, the Admin console steps, the suspend/archive/delete cost table and
   when deleting is cheaper. No third-party price is repeated (Rule 9). Linked from the pricing,
   unused-licences and licence-management pages in both languages, the home page's guide list, the
   public-page nav, `llms.txt`, and the sitemap (generated).
2. **Pricing pages, EN and DE:** a "for 1, 5, 10 or 25 users" table and a worked sentence for a
   team of ten, computed from the price table through a new `{{COST:...}}` placeholder (never
   typed); a "Gmail for business" section; an FAQ on Ireland/UK/US (EN) and Austria/Switzerland
   (DE) that links Google's country pages and converts nothing; a link to the Archived User guide.
   The title, H1 and description carry the year the prices were confirmed (`{{AS_OF_YEAR}}`, from
   the table's newest capture date), so "2026" is a fact about the prices, not a typed year.
3. **DE licence-management:** title "Google Workspace Lizenzen: zuweisen, entfernen, senken", H1
   "Google Workspace Lizenzmanagement: Lizenzen zuweisen, entfernen und senken".
4. `updated` bumped on every edited guide; the sitemap's `lastmod` follows.

Tests: `GuideTest` (the new placeholder's arithmetic and its failure modes), `GuidesApiTest` (the
new pair's canonical, hreflang, dates and links; the worked examples equal the table; the titles
still fit 60 characters), `landing.test.tsx` (home-page links equal in React and static HTML).

## 5. Not done, and why

- **No price for the Archived User licence.** Google states none; vendors quote $2 to $7 a month
  with no source. A number here would break Rule 9. If the owner's own Admin console shows the price
  for their Business Starter domain, that figure, with the date and plan, could go in the price CSV
  as a new SKU row and the guide could quote it as `LIST_PRICE_ESTIMATE`.
- **No GBP or USD prices.** "google workspace pricing uk" (20 impressions, position 85) and UK
  traffic in general want pounds. Seeding GBP rows means a person reads Google's UK page with the
  annual toggle in each state, as was done for EUR, and it changes what GBP tenants see in the
  product. Owner's call.
- **No Polish or Dutch page** (§2).
- **No FAQPage structured data on the guides.** Google shows FAQ rich results only for government
  and health sites since 2023; the gain would be marginal for AI engines, which read the text
  anyway. Not worth the code.
- **Price history section** (the audit's suggestion): the exact dates and old figures need
  checking against a source before they can be typed. Deferred.

## 6. What to look at next time (two to three weeks)

- Whether "archive user license cost" impressions move to the new page and onto page one; it is the
  one query where the SERP was empty.
- Whether "team of 10" and "gmail for business" queries rise on the pricing pages.
- Whether "google workspace lizenzen" consolidates on the DE licence-management page.
- The next new pages the audit ranked, now in data order: "suspend vs archive vs delete" is largely
  covered by the new guide's table; "Google Workspace license audit checklist" and "edition
  right-sizing" remain. A UK pricing page only if GBP rows are seeded.
- Clicks. Impressions without clicks beyond position 20 are expected; once a head term reaches the
  top 10, the title and description decide, and the pricing titles now carry the year for that.

## 7. Bing Webmaster Tools, checked the same evening

Bing had indexed nothing in the 18 days since the site was registered there (Site Explorer empty,
Search Performance 1 impression and 0 clicks, AI Performance 0 Copilot citations), although the
sitemap was fetched successfully on 30 October and IndexNow received the 16 URLs of today's deploy
(HTTP 200 in the deploy log; the Bing IndexNow page lists them).

**Cause, from Bing's own URL Inspection of `/`.** The stored verdict was "Discovered but not crawled,
page fetch failed (DNS)", which is stale: DNS resolves from Route 53's four nameservers and every public
resolver, there is no DNSSEC and no IPv6 record, and Bing's Live URL test fetched the page fine. The
Live test then reported "H1 tag missing", and its rendered HTML showed why: the body was the app's
outage alert, "We can't reach the service right now", with no heading and none of the landing copy.
Bing's renderer runs the JavaScript and obeys robots.txt for the page's own requests; `Disallow: /api/`
blocked `App`'s first call to `/api/v1/session`, a blocked fetch rejects like a network failure, and
`fetchJson` maps that to the "unavailable" state. **Google confirmed it the same evening:** Search
Console's live test of `/` lists page resources "1/8 couldn't be loaded", the one XHR request "Googlebot
blocked by robots.txt". So Google has been rendering the start page the same way (the guides are
server-rendered and unaffected, which fits where the impressions are).

**Done.** `frontend/public/robots.txt` now allows `/api/v1/session` (signed out it answers 401 and
nothing else), with `frontend/src/robots.test.ts` so neither half of the rule is dropped silently
(deployed as a2e9146; Bing's robots.txt tester then reported the path "Allowed" for Bingbot, but its
Live URL test a minute later still rendered the alert, so its renderer either caches robots.txt or
gives the call less time than it needs). So `App` no longer depends on that call for a browser the
server has not marked as signed in (`wr_app`, the same cookie index.html's inline script reads): such
a browser is shown Connect at once, before the session answers, and stays on Connect however the
request fails (rejected, 4xx, 5xx, or a 200 with an empty or foreign body, which is what a renderer may
hand back for a request it would not make); the outage alert is reserved for a marked browser, the only
one a Connect-during-outage could loop through consent. In
the Bing UI: the home page and the other 15 sitemap URLs submitted by hand (quota 100/day, 84 left), the
sitemap resubmitted (Processing; Bing still counted the old 14 URLs). Nothing technical blocks
Bingbot otherwise: fetches as Bingbot return 200, robots.txt allows the public pages, the IndexNow key
file is served.

**Re-check in a week (owner's Microsoft account, or Chrome as today):** URL Inspection → Live URL of
`https://workspaceradar.com/` should report no missing H1 and the rendered body should be the
Connect copy; Site Explorer should list indexed URLs; the sitemap row should say 16.
