# SEO / GEO audit of workspaceradar.com — 2026-10-16

*Method: every public page fetched live with headers (14 sitemap URLs + robots, llms.txt, sitemap,
manifest, a 404); Search Console queried through the API (property `sc-domain:workspaceradar.com`,
2026-10-05 to 2026-10-16); five parallel audits (technical, content/E-E-A-T + citability, schema,
AI visibility/brand, competitors). Live SERPs were checked from a German IP with `gl=us`; Google
blocked the German queries after eight, so the three DE SERPs come from Startpage (Google's index).
The three headline technical claims were re-verified by hand. Everything marked "not verified" was
not checked. Companion documents: `SEO-KEYWORDS.md` (keyword plan), the `gsc-access` memory
(how to query Search Console).*

## 0. Verdict

**Composite GEO score: 43/100 ("Poor"), and that number is mostly age.** The on-site work is
sound: every public page is complete static HTML that all 17 search and AI crawlers tested receive
byte-identical, canonicals and hreflang are correct, JSON-LD parses everywhere and matches the
visible text, and the guides open with direct answers and dated prices. What drags the score is
what a 11-day-old domain cannot have yet (no third-party mention anywhere, Brand 4/100) plus **one
missing registration that halves the reachable market: Bing has zero pages indexed, so ChatGPT
search and Copilot cannot cite the site at all.**

| Category | Score | Weight | Weighted |
|---|---|---|---|
| AI citability | 58 | 25% | 14.5 |
| Brand authority | 4 | 20% | 0.8 |
| Content E-E-A-T | 41 | 20% | 8.2 |
| Technical GEO | 85 | 15% | 12.8 |
| Schema / structured data | 30 | 10% | 3.0 |
| Platform optimisation | 42 | 10% | 4.2 |
| **Overall** | | | **43** |

### Search Console, 2026-10-05 → 2026-10-16 (dataState all)

| | |
|---|---|
| Impressions / clicks | 92 / 0 |
| Indexed | 12 of 14 sitemap URLs. `/support` and `/microsoft-365-license-optimization` are "URL is unknown to Google" (indexing was never successfully requested; quota each time) |
| Pages with impressions | `/google-workspace-pricing` 57 (avg pos 55.6), `/de/google-workspace-preise` 17 (49.3), `/google-workspace-license-management` 7 (37.6), `/` 4 (2.8), `/de/google-workspace-lizenzmanagement` 4 (10.2), `/privacy` 4, `/dpa` 3, `/unused-google-workspace-licenses` 2 (10.0), `/de/ungenutzte-…` 1 (19) |
| Top queries | "google workspace pricing" 11 (pos 77), "google workspace cost" 7 (79), "google workspace license management" 3 (40), "google workspace lizenzen" 2 (18) |
| Countries | DE 19, IT 15, NL 11, US 10, GB 8 |
| Devices | desktop 81, mobile 10 |
| Rich results detected by Google | none on any page |

Two things in that data matter more than the totals:

1. **The German pricing page draws the wrong intent.** 11 of its 17 impressions are "google
   business kosten", "google my business preise", "google unternehmensprofil kosten",
   "brancheneintrag kosten": people pricing a *Google Business Profile*, not Workspace. The title
   and lead should say "Google Workspace (früher G Suite)" and never the bare word "Business"
   where it could read as Business Profile.
2. **Other European languages are hitting the English pricing page**: "google workspace prijzen /
   prijs / hoeveel kost" (NL), "pris / priser" (SE, NO), "cena" (PL/CZ). Italy is the second
   country by impressions with no Italian query visible. This is a signal, not yet a plan: when
   the 2026-10-23 review happens, a NL pricing page is the cheapest next locale if NL impressions
   are still there.

## 1. Critical and high findings

### C1. Bing has 0 pages indexed; no Bing Webmaster Tools, no IndexNow  (HIGH, one afternoon)
Verified today: `site:workspaceradar.com` on Bing returns unrelated fallback results. ChatGPT
search (OAI-SearchBot) and Copilot discover through Bing's index, so **every ChatGPT/Copilot
answer in our topic is lost by default, not by competition.** Fix: Bing Webmaster Tools → "Import
from Google Search Console" (one click, no DNS change) → submit `sitemap.xml` → generate an
IndexNow key, serve it as `/<key>.txt` from Caddy's static root, and POST the changed URLs to
`https://api.indexnow.org/indexnow` in the deploy step (one call covers Bing, Yandex, Naver,
Seznam). Needs the owner's Microsoft account for the first step.

### C2. Two pages still unknown to Google  (HIGH, five minutes in the GSC UI)
`/support` and `/microsoft-365-license-optimization`. Request indexing from the property overview
("Inspect any URL" → "Request indexing"); the API cannot do it. Try before 10:00, the daily quota
has been hit three evenings running.

### C3. No entity layer in the structured data  (HIGH)
`Organization` is declared 15 times (author/publisher on every guide, publisher on the homepage)
and defined 0 times: no `@id`, no `sameAs`, no `address`, no `contactPoint`, no `WebSite`, no
`BreadcrumbList`, no `datePublished`. Engines merge the copies on string equality and have no node
to hang the Marketplace listing, directory profiles or the Impressum address on. Ready-to-paste
drafts are in §5. Also add `"alternateName": "Workspace Radar"`: every engine tokenises the brand
as "workspace" + "radar" today and returns TimeZero's marine "Radar WorkSpace" for the exact name.

### C4. Nothing third-party names the site  (HIGH, structural)
Searched: Marketplace (not listed), G2, Capterra, AlternativeTo, SaaSHub, Product Hunt, Crunchbase,
Wikidata, GitHub, Reddit, Wayback: **not found on any.** Expected at 11 days; the floor is 0–5.
The five free actions compatible with Rule 6 (SEO + Marketplace only), fastest first:
1. the Marketplace listing (already roadmap item 3; it is also the strongest entity page, Google's
   own, and ranks on page 1 for two of our queries via G License Manager and AppsEDU);
2. AlternativeTo (as an alternative to G License Manager, Reach Seats, Workspace Audit), SaaSHub,
   Capterra/GetApp free listing, Crunchbase profile. Hold Product Hunt until the Marketplace listing
   exists;
3. a GitHub organisation `workspaceradar` with one small public repo: a read-only Apps Script / GAM
   recipe that pulls Reports API activity (not `lastLoginTime`) over 90 days, linked from the
   unused-licences guide. labnol's last-login Apps Script ranks #1 for "find inactive google
   workspace users"; nobody has published the activity version;
4. answer, don't post: the Google Workspace Admin Community threads and Web Applications Stack
   Exchange questions that already rank for our queries (list in §7). Reddit threads rank #2–5 on
   four of our eight US SERPs; whether answering there is inside Rule 6 is the owner's call;
5. the Organization schema upgrade (C3), so engines can merge 1–4 into one entity.
Not recommended: a Wikidata item (would be deleted for lack of references), per-bot robots lines.

### C5. Homepage `content-language` echoes the visitor's `Accept-Language`  (MEDIUM, two lines)
Verified: `curl -H 'Accept-Language: de-DE' /` → `content-language: de-DE` on an English page
with `<html lang="en">`; the guides send none; default is `en-US` while the guides say `en-GB`.
Spring's welcome-page view with `AcceptHeaderLocaleResolver`. Fix in `application.yml`:
`spring.web.locale: en_GB`, `spring.web.locale-resolver: fixed`; and `lang="en-GB"` in
`frontend/index.html` so homepage, guides and header agree.

### C6. No `Cache-Control` on any static asset  (MEDIUM)
`/assets/index-*.js` (322 KB raw / 106 KB gz), the CSS, every `/fonts/*.woff2`, icons and
`og-image.jpg` ship with only `Last-Modified`. Hashed filenames should be
`public, max-age=31536000, immutable`; today each return visit sends ~10 conditional GETs before
the app paints. One `WebMvcConfigurer.addResourceHandlers` block for `/assets/**` and `/fonts/**`.
`SecurityHeadersFilter` already forces `no-cache` on `/` and `/index.html`, which stays.

### C7. Homepage is blank until the React bundle runs, for every JS visitor  (MEDIUM)
`.js .static-landing{display:none}` hides the static landing before first paint for everyone with
JavaScript, including signed-out visitors and Google's renderer, so LCP waits on 106 KB gz of JS
plus a MUI render. No cloaking or duplicate-content risk (the static copy equals `Connect.tsx`,
test-enforced); the cost is LCP only. Fix: hide the static landing only when a sign-in marker exists
(a non-HttpOnly cookie set at sign-in, read via `document.cookie`); `src/landing.test.tsx:124`
asserts the current rule and changes with it.

### C8. Sitemap `lastmod` is hand-maintained and already wrong  (MEDIUM, five minutes)
`/` says 2026-10-13 (index.html changed 2026-10-15), `/privacy` says 2026-10-05 (privacy changed
2026-10-13), `/support` 2026-10-05 (changed 2026-10-06); `/terms`, `/dpa`, `/impressum`,
`/contact` have none. Google discounts `lastmod` for the whole file once it is unreliable, and the
HTTP `Last-Modified` is deploy time everywhere, so there is no fallback. Generate it at build time
from `git log -1 --format=%as` per source, or correct the six values now; drop `changefreq` and
`priority` (ignored).

## 2. Content and citability (58/100, E-E-A-T 41/100)

Per-page facts (main content only):

| Page | Target (volume, US / DE) | Words | Opens with a direct answer | Quotable blocks | Visible date | External sources | FAQ | FAQPage schema |
|---|---|---|---|---|---|---|---|---|
| `/` | brand; reduce cost | 773 | partly (H1 is a pitch) | 3 | no | 0 | 6 | yes |
| `/google-workspace-pricing` | pricing 10k–100k | 906 | **yes, exemplary** (prices + plan split + VAT + date in 64 words) | 5 | yes (inline "as of 10 Oct 2026") | **0 links** (source named, not linked) | 5 | no |
| `/de/google-workspace-preise` | preise 1k–10k DE | 820 | yes | 5 | yes | **0** | 5 | no |
| `/unused-google-workspace-licenses` | unused (—) | 1,110 | yes, definition sentence | 4 | no | **0** (the DE twin has 3) | 4 | no |
| `/de/ungenutzte-…` | — | 1,098 | yes | 4 | no | 3 Google Help | 4 | no |
| `/google-workspace-license-management` | 10–100 / Lizenzmanagement 100–1k | 1,223 | yes | 6 | no | 3 Google Help (footer) | 5 | no |
| `/de/google-workspace-lizenzmanagement` | 100–1k DE | 1,236 | yes | 6 | no | 3 | 5 | no |
| `/microsoft-365-license-optimization` | 10–100 | 1,251 | yes | 7 | no | 7 Microsoft Learn | 5 | no |

Strengths worth keeping: definition sentences ("An unused Google Workspace license is one you pay
for that does no work"), exact Admin console paths and CSV column names, the 24-hour reassignment
delay, "Google bills for licenses, not for people who use Workspace". That is operator knowledge
competitors' blogs don't have.

**The nine citability fixes, in order of the page's search value** (full BEFORE/AFTER in the
content report; summarised):

1. **Pricing EN + DE: link the source and attribute the date.** The most-cited claim on the site
   says "Google's published standard prices for Ireland" with no `<a>`. Add the Ireland pricing
   URL inline, keep "as of 10 October 2026", say "Google Workspace (formerly G Suite)" once (33k US
   searches/month still use the old name; the phrase appears nowhere on the site), and state that
   Google publishes no Enterprise/Frontline price. The incumbent EUR answers (hosterion 2023,
   OMR/PIK 5,75/11,50/17,25 €) are stale and engines flag them; a current, dated, linked euro
   table is the most winnable citation the site has.
2. **Pricing: the annual-plan rule is stated three times and cited only on the license-management
   page.** Link `knowledge.workspace.google.com/admin/billing/reduce-user-licenses` where the
   FAQ says "Not during the term", and use Google's own names once ("Annual/Fixed-Term Plan",
   "Flexible Plan") so the passage matches the vocabulary an engine also reads in Google Help.
3. **Pricing: add a per-user-per-year column** (€81.60 / €163.20 / €253.20 annual) and give the
   16% sentence a subject: "Google Workspace's annual plan is about 16% cheaper per user than its
   Flexible plan (October 2026 list prices)". "The annual plan is about 16% cheaper per user" has
   no subject an engine can quote standalone.
4. **Unused-licences EN: the differentiator is argued in bullets, never laid out as the table an
   engine lifts.** Add a definition pair (last-sign-in inactivity vs activity-based inactivity) and
   a 4-column table: signal / what it measures / what it misses / where in the Admin console,
   including the 1–3 day report lag that the support page already admits. Every competitor page
   that ranks (monitorworkspace, Revolgy, Reach Seats, Patronum, CloudEagle, labnol, xFanatical,
   Terrier) uses last sign-in; this section is unopposed.
5. **Unused-licences EN has zero sources; its German twin cites three Google Help pages.** Copy
   them over (without `?hl=de`). Make the 90-day threshold attributable (the M365 page already
   cites Microsoft's 90–180-day guidance).
6. **Homepage: the first `<p>` should carry the "X is …" sentence**, not the FAQ at the bottom:
   "WorkspaceRadar is a read-only Google Workspace (formerly G Suite) app that finds licences
   nobody uses and prices each one in euros. It reads the Admin SDK Reports API usage report for
   every user on N sample dates across 90 days and treats a seat as idle when every sampled date
   shows no Gmail, Drive or Chat activity." Fill N from the scanner.
7. **Every guide: a visible "Published 13 October 2026 · Checked against Google Admin Help
   13 October 2026" line** under the H1, and `datePublished` in the Article (git has the real
   values: all seven first committed 2026-10-13).
8. **License-management: cite Google at the sentence**, not only in a footer ("Google's Admin Help
   ('How licensing works') states that several people can't share a single license").
9. **Trim titles and descriptions.** Guide titles run 79–98 characters, the homepage 82; Google
   cuts near 60. Descriptions 163–181 (limit ~160). Front matter in `backend/src/main/resources/guides/*.md`.

**E-E-A-T gaps.** No author anywhere (every Article's author is the Organization), no about page,
no first-hand line ("in our scans, Google's Apps usage report lagged by X days"), no original
statistic. The Impressum already publishes the operator's name, so a `Person` as `founder` costs no
new exposure; making the person the *author* of the guides is a personal-brand decision for the
owner. Once a handful of domains have connected, one aggregate sentence ("across the first N domains
scanned, X% of licensed seats showed no Gmail, Drive or Chat activity in 90 days") would be the
most-cited thing on the site. The "not affiliated with Google" line exists only on the homepage;
put it in every guide footer.

**Copy that reads as monitoring people** (the brand risk `SEO-KEYWORDS.md` flagged; sensitive for
German works councils). Fix these; the rest of the site is disciplined:
- homepage: "Who holds a paid Gemini licence, and whether they have used Gemini" → "Paid Gemini
  add-on licences that show no Gemini activity"; "See which Workspace apps each user has actually
  used" → "See per-account usage counts for Gmail, Drive and Chat"; FAQ "how many emails someone
  received on a day" → "whether an account showed any Gmail activity on a sampled day";
- unused-licences EN/DE lead: "check what each person has actually done" / "was jede Person …
  tatsächlich getan hat" → "whether each account shows any activity";
- EN/DE/M365: "check the doubtful ones with the person's manager" → "with the team that owns them";
- M365 "Show real names in reports" step: add the § 87 (1) Nr. 6 BetrVG co-determination caveat;
- privacy policy "Weekly monitoring" → "Weekly rescan" (the support page already says scan);
- one defusing sentence on the homepage: "WorkspaceRadar looks at licences, not at people."

## 3. Technical (85/100)

Verified fine, no action: SSR on every page and identical bytes to GPTBot, ClaudeBot, PerplexityBot,
Google-Extended, Bingbot, CCBot, Applebot-Extended, Bytespider and eight more; canonicals absolute
and self-referencing on all 14 pages including under query strings; hreflang reciprocal with
`x-default` → EN on all three pairs; `og-image.jpg` 1200×630; manifest and icons valid; viewport
everywhere; HTML TTFB 100–130 ms, HTTP/2 with h3 advertised; 404 is a real HTML 404 with `noindex`
for any client that accepts HTML (the JSON body is only for `Accept: */*` clients); no
`X-Robots-Tag`, no meta robots anywhere.

Beyond C5–C8, low-priority: `/index.html` returns the homepage with status 200 (add
`redir /index.html / permanent` to the Caddyfile); `encode zstd gzip` instead of gzip only;
`/impressum` is `lang="de"` with an English meta description; Twitter Card tag and
`og:image:width/height` only on the homepage; guides emit `og:type=website` (should be `article`
with `article:published_time`); `/contact` is served without charset; `/de` and `/de/` → 404 (no
German hub; redirect to the DE pricing guide); no `Permissions-Policy` header; trailing-slash URLs
404 instead of redirecting (nothing links them; a 301 would be more robust).

## 4. AI visibility: llms.txt and crawlers (crawlers 100, llms.txt 70)

`llms.txt` is present, well written and covers every page, but two sections break the llmstxt.org
format: "What one scan finds" and "Facts" are H2 sections of non-link bullets, and spec-conformant
parsers keep only `- [title](url)` lines, so exactly the content an LLM should quote (permissions,
price, trademark line, the seven finding types) is in the place parsers discard. Move both blocks
into the prose above the first H2; add `## Optional` for terms, DPA, impressum, contact; add the two
missing link descriptions (Terms, DPA); serve `text/plain; charset=utf-8` (the file contains €).
An `llms-full.txt` is cheap for a 14-page site (~8,600 words): one H1 per page with
`Source:`/`Last updated:` lines, generated from the same source as the HTML under a drift test like
`landing.test.tsx`. Competitors: Patronum, GAT Labs, Torii, Reach Seats, Florbs, Revolgy,
monitorworkspace, CloudEagle, BetterCloud all serve one; Zylo, Zenphi, CloudM, AppsEDU do not.

## 5. Schema (30/100): what to add

Everything present validates and matches visible text byte-for-byte (verified by script: 6/6 FAQ
pairs, 7/7 featureList strings). Nothing enforces that match; add an equality test next to
`landing.test.tsx` for the FAQPage block and `featureList`.

Add, in this order (full JSON drafts with the real Impressum facts are in the schema report; the
shapes):
1. **Homepage `@graph`**: `Organization` with `@id https://workspaceradar.com/#organization`,
   `logo` as `ImageObject` 512×512, `email`, `contactPoint` (customer support, en/de, `/contact`),
   `address` (Erlangen; the street is already public on `/impressum`, include or omit it by choice),
   `founder` Person, `alternateName "Workspace Radar"`, `knowsAbout`; `WebSite` with `@id`,
   `inLanguage ["en-GB","de"]`, no `SearchAction` (there is no site search); `WebPage` with
   `speakable` on `main.static-landing > h1` and `h1 + p`; `SoftwareApplication` gains `@id`,
   `isAccessibleForFree: true`, `inLanguage`, publisher by `@id`; `FAQPage` gains
   `mainEntityOfPage`. Ship **without** `sameAs` until a real profile exists; never placeholders.
2. **Guide template (`Guide.jsonLd()`)**: `published:` front matter → `datePublished`;
   `Article` → `TechArticle` on the five how-to guides (keep `Article` on the two pricing guides);
   `@id`s, `isPartOf` → `#website`, `BreadcrumbList` (two levels), `citation` pulled from each
   page's own Sources links, `speakable` on `main > h1` / `main > h1 + p`, `image` as ImageObject,
   compact Organization copy per page (Google resolves `@id` within one page only).
3. **FAQPage on the guides** only if generated from the rendered HTML; render the Questions
   section as `<dl>`/`<dt>`/`<dd>` instead of `<p><strong>`, which is also what LLM extractors key
   on. Google has shown no FAQ rich results for commercial sites since 2023; Bing and LLM crawlers
   still parse it. Keep the homepage FAQPage: it is the only machine-readable statement of
   WorkspaceRadar's own price until `offers` ships.
4. **Do not add** `Product`/`Offer` for Google's prices on the pricing guide (it would assert this
   page sells Business Standard at €13.60; that draws manual actions). Use `about` with three
   `Product` names and no prices. **Do not add** `HowTo` (removed from Google in 2023; the `<ol>`
   already reads cleanly). WorkspaceRadar's own `offers` block stays out until billing is live; the
   draft (free tier + 4 paid Offers with `UnitPriceSpecification`, confirm `valueAddedTaxIncluded`
   against how Stripe displays) is in the schema report.

## 6. Competitors: SERPs today and what changed

**workspaceradar.com is on page 1 of none of 11 queries.** No AI Overview label appeared in any US
SERP text (not verified by screenshot); People-also-ask on all eight. Google's own Help pages hold
#1 on five of eight.

| Query (gl=us) | Page-1 holders | Read |
|---|---|---|
| unused google workspace licenses | Google Help, **Reddit r/it** (#2, with r/gsuite sitelinks), monitorworkspace, Revolgy, Google Help thread, Zylo, **Reach Seats #7** (was #9), Zenphi (archived-user page) | thin vendor blogs; beatable |
| google workspace inactive users | Google Help ×3, Torii (reactivate how-to), Reddit r/gsuite, YouTube xFanatical, googleadminbootcamp, labnol | consumer "inactive account" intent pollutes; every result is last-login |
| google workspace license management | Google Help ×3, **G License Manager listing #3**, developers.google.com, Zylo, Torii, CloudFuze, YouTube | Google-owned; unchanged since 2026-10-03 |
| reduce google workspace cost | Google Help "Reduce user licenses", silentinfotech, Help thread, GAT Labs, Reddit (downgrade threads), Google pricing, googally, onsitehelper | "downgrade my plan" intent, not "reclaim seats" |
| google workspace pricing / cost per user | Google ×2–3, CDW, Lark, Mailbird, emailvendorselection, eesel.ai, **Capterra #8**, Neo Mail Shorts carousel | hard; this is where our 57 impressions sit at position 55–80 |
| find inactive google workspace users | labnol (Apps Script), Help thread, Reddit, Google Help, xFanatical, YouTube HiView, frontierzero, Torii | scripts and add-ons, all last-login |
| google workspace license audit | Google Help audit tool, Admin Audit API, **Workspace Audit by AppsEDU #3**, Reddit "2026 renewal", Reach Seats, GAT Labs | audit-log intent, as predicted; skip |
| DE: preise / kosten / lizenzmanagement (Startpage) | Google, Seibert (reseller), emailtooltester.de, **OMR Reviews (5,75 €, stale)**, PIK (stale), Reddit r/googleworkspace "Preiserhöhung schon wieder" (Feb 2026, 114 up), Seibert, GMinds, SERGO | no German vendor content on licence optimisation; our DE pages have an open field |

**The wedge still holds (checked 2026-10-16).** G License Manager (listing updated 2026-01-20,
1M+ installs, 5 ratings): Sheets + Directory *write* + licensing scopes, **no Reports scope**, its
"cost saving opportunities" are three last-login rules, **no currency figure anywhere**. Workspace
Audit by AppsEDU: 35K+ seats / 33 ratings, unchanged since 2026-09-23. Reach Seats: now Microsoft
365/Workspace/GitHub/Slack/Zoom/Jira, $49–249/month, "last-login telemetry", 30 days, "$" per seat
with currency never named, still not on the Marketplace, no blog post since May 2026, and its new
llms.txt calls it "read-only" (our language). New names, none closing the wedge: Terrier (Reports
→ Accounts last activity, early access, quotes a wrong $14.40), SeatMap.AI, OptyStack, ShiftControl,
Gladmin (Marketplace, free, 25 ratings), SheetOps, SERGO (Hamburg, inventory only). Closest to
activity-based is GAT Labs (IMAP/OAuth/delegate/Drive-event signals) but enterprise, sales-led, no
cost join. Nobody joins activity to cost; nobody prices in EUR.

**What ranking pages have that ours don't:** Archived User licences as a cost lever (Zenphi,
Patronum, GAT Labs, Terrier; we mention archiving only in an FAQ); edition right-sizing Plus →
Standard; pooled storage; shared mailboxes/service accounts as a category (monitorworkspace,
Terrier, GAT Labs); an Enterprise/Frontline/Gemini SKU table (Zylo); GAM/Apps Script export
commands (Reach Seats, Terrier, labnol, xFanatical, and they rank for "find inactive…"); an
offboarding/quarterly-audit cadence; **an Admin console screenshot** (only Patronum; nobody shows
the Reports → User reports → Accounts screen that is our method); named authors with headshots;
a savings worked example.

**What they get wrong that we can state correctly, with Google's page linked:** prices (CloudEagle
$6/12/18 pre-2025 and "Lorem ipsum" leftovers, Terrier $14.40, Revolgy "over $200/yr" for Plus, DE
OMR/PIK 5,75 €); suspended users (Reach Seats hedges "may still count", Torii omits; Google says
charged the same on both plans); Reports lag ("48 hours" Reach Seats/Terrier, "3 days" Patronum;
cite Google's exact figure and the edition-dependent retention); Zylo's "53% unused / $220,000"
is unsourced and repeated by Terrier, don't cite it; Archived User price (Patronum says no public
price, Zenphi says $2–7 by edition: **verify on Google's AU help page before stating either**).

**GEO posture of the set:** nobody blocks ClaudeBot/GPTBot/PerplexityBot; Torii and GAT Labs
explicitly invite them; monitorworkspace blocks Google-Extended/CCBot/Bytespider. FAQPage schema:
Zylo, Zenphi, Torii, CloudEagle, Reach Seats (plus HowTo and nine Offers on its homepage). Our gap
is FAQPage/author entity, not crawler access.

## 7. Content gaps (15), split by the 2026-10-23 pause

Owner decision 2026-10-13: no new guides before the Search Console review on 2026-10-23. So:

**Improve existing pages now** (allowed):
- Pricing: per-user-per-year column; "Price history" H2 (2023, Mar 2025 +$2 Gemini, the Feb 2026
  "+$2 again" Reddit thread ranks in DE for "kosten"); "Enterprise and Frontline: no public price,
  Business caps at 300 users" H2; Gemini add-on cost; worked examples for 1/3/5/10 users under the
  calculator (Neo Mail Shorts rank for exactly these); DE page: "Reseller vs direkt" FAQ (Seibert,
  PIK, GMinds rank) and the Business-Profile disambiguation from §0.
- Unused-licences: the activity-vs-sign-in table and a Reports → Accounts screenshot (PAA
  "Do you pay for suspended users?" is already answered; FAQPage schema lets it compete); users who
  never signed in (`lastLoginTime` 1970) and 30-day-old unused accounts; shared mailboxes and
  service accounts section; exact report column names the DE page already has.
- License-management: "Turn off automatic licensing" exact steps (PASF); "Reduce licenses /
  auto-renew with fewer" exact click path (PAA ×3); consolidate the Annual/Fixed-Term vs Flexible
  rule with Google's names and link; DE: "Lizenz entfernen ohne Nutzer zu löschen" steps (the
  r/gsuite thread `1eo1uqm` ranks in DE).

**New pages after 2026-10-23**, ranked by how empty the SERP is:
1. Archived User licence: what it costs, EN + DE ("archivierte Nutzer Lizenz Kosten": nobody in DE).
2. Suspend vs archive vs delete a user: cost, data, Vault.
3. Google Workspace license audit checklist.
4. Edition right-sizing: Plus → Standard, what you lose, what you save.
5. The Reports API explained for admins who script (`/google-workspace-reports-api-activity`), home
   of the first-hand lag measurement and the GitHub recipe.
6. Shared mailbox without a licence (Group collaborative inbox vs alias vs paid account).
7. Offboarding: licences and data only, not an HR checklist.
8. A NL pricing page, if the Dutch impressions on the EN page persist.
Later and hard: Workspace vs Microsoft 365 cost (PAA, buero-kaizen ranks in DE); "saas licenses"
(funded platforms + Gartner, as the keyword plan already says).

## 8. Quick wins (this week, no spend, in order)

*Status 2026-10-16, same day: items 3 to 6 are implemented on `master` (commits 7ed56c9..HEAD,
plan `docs/superpowers/plans/2026-10-16-seo-geo-audit-fixes.md`), plus the IndexNow deploy ping
(`infra/lightsail/deploy.sh`), a generated `/sitemap.xml`, `/llms-full.txt`, TechArticle and
breadcrumb data on the guides, trailing-slash and `/index.html` redirects, Permissions-Policy, the
"monitoring people" copy fixes and the trimmed titles. Not code, still the owner's: items 1, 2 and 7
(Bing Webmaster Tools, the two indexing requests, the directory profiles, then `sameAs`). Deferred on
purpose: the §7 content expansions, which each need a fact checked against Google's pages first.*

1. Bing Webmaster Tools import + sitemap + IndexNow (C1). Owner's Microsoft account needed.
2. Request indexing for `/support` and `/microsoft-365-license-optimization` before 10:00 (C2).
3. `spring.web.locale` fixed + `lang="en-GB"` on the homepage (C5); immutable caching on
   `/assets/**` and `/fonts/**` (C6); fix the six sitemap `lastmod` values (C8);
   `redir /index.html /` in the Caddyfile. One deploy.
4. Pricing EN + DE: link the Ireland pricing URL, add "formerly G Suite", link the reduce-licences
   Help page in the FAQ, per-year column, fix the DE title/lead so it cannot read as Google
   Business Profile. Same deploy.
5. llms.txt format fix (two sections into the prose, `## Optional`, charset) + `llms-full.txt`
   with a drift test.
6. Organization `@id` + `alternateName` + address + contactPoint, WebSite, WebPage/speakable,
   `datePublished`, visible dates on every guide; the FAQPage/featureList equality test.
7. Directory listings: AlternativeTo, SaaSHub, Capterra/GetApp, Crunchbase. Then `sameAs`.

## 9. Not verified / caveats

Google DE SERPs (CAPTCHA; Startpage used); "ungenutzte google workspace lizenzen" SERP; exact URLs
of most ranking Reddit threads (two verified: `r/googleworkspace/comments/1rea3qa`,
`r/gsuite/comments/1eo1uqm`); absence of AI Overviews (text capture only); Terrier/Florbs JSON-LD
(JS-rendered); Common Crawl inclusion (API timed out); Perplexity citations (JS-only UI); Reddit
brand mentions (API 403). Score weights are the geo-audit skill's defaults, not Google's.
