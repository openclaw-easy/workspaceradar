# SEO/GEO audit fixes — implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Ship every on-site fix recommended by `docs/SEO-GEO-AUDIT-2026-10-16.md` (§1 C3, C5–C8; §2 fixes 1–9 and the "monitoring people" copy; §3 low items; §4 llms.txt; §5 schema 1–2; §8 items 3–6 and IndexNow) in one deploy, each change pinned by a test.

**Architecture:** The public pages stay server-rendered: guides from `resources/guides/*.md` through `Guide`/`GuideController`, legal pages through `LegalController`, both wrapped by `PublicPage.html`. The homepage stays `frontend/index.html` with a static copy of `Connect.tsx` (test-enforced equality). Two hand-maintained public files move behind controllers so they can't drift: `/sitemap.xml` is generated from the pages' own `updated` dates, `/llms.txt` is served with a charset and `/llms-full.txt` is generated from the rendered guides. The homepage hides its static landing only for signed-in browsers, told apart by a non-HttpOnly marker cookie the server sets on `/`.

**Tech Stack:** Kotlin + Spring Boot 3 (MockMvc tests on Testcontainers Postgres, Docker is up), React/TS + Vitest, Caddy, bash.

**Spec:** `docs/SEO-GEO-AUDIT-2026-10-16.md` (the audit; its §8 is the ordered list this implements).

## Global Constraints

- CLAUDE.md Rule 6: no social-network distribution; Rule 8: the copy never promises deletion; Rule 9: no figure that isn't measured (no `offers`, no `aggregateRating`, no sample savings).
- House spelling: the app and homepage say "licence"; guide headlines and `<title>`s say "license" (searchers do).
- Copy is about licences and accounts, never about people's behaviour (`docs/SEO-KEYWORDS.md`, the "radar" note). Replace "what each person has done", "the person's manager", "how many emails someone received", "weekly monitoring".
- `frontend/index.html` static landing must equal `Connect.tsx` block for block (`src/landing.test.tsx`); edit both together.
- The CSP allows the inline script by hash: changing the inline script in `index.html` means recomputing `SecurityHeadersFilter.INLINE_SCRIPT_HASH` (`SecurityHeadersTest` checks).
- The homepage `/` and `/index.html` keep `Cache-Control: no-cache` + `Vary: Cookie` (two CSPs share one URL).
- Prices in guides are never typed: placeholders only. `GuidesApiTest` requires every guide description 80–200 chars; `LegalPagesApiTest` requires legal descriptions 50–200 and unique.
- Do not add `Product`/`Offer` for Google's prices, no `HowTo`, no `sameAs` placeholders, no WorkspaceRadar `offers` (billing is dark).
- Backend tests: `cd backend && ./gradlew test` (Docker must be running). Frontend: `cd frontend && npm test && npm run lint && npm run build`. Run the whole suites before the final commit; coverage gates are 80%.
- Commit per task with the attribution line from the session reminder. Do not push or deploy; the parent session does that.

## Review Focus

1. A signed-in admin whose session predates this deploy loads `/`: the marker cookie is set on that response, so the static landing is hidden on that very load (cookie from the response is visible to the inline script). Test: `SecurityHeadersTest` asserts `Set-Cookie: wr_app=1` on a signed-in GET `/` and `Max-Age=0` on a signed-out one.
2. `/assets/**` immutable caching must not leak onto `/` or `/index.html`: no global `spring.web.resources.cache` setting. Test: GET `/` still `no-cache` after the resource handler is added.
3. The generated sitemap must list exactly the public pages and no app route; its guide `lastmod`s must equal each guide's `updated`. Test in `SitemapApiTest`.
4. `llms-full.txt` must contain no `{{` placeholder, no HTML tag and no calculator form. Test in `LlmsApiTest`.
5. The pricing guides' new per-year column must be `annualMinor * 12` in the guide's locale, never a typed figure. Test in `GuideTest`.

---

### Task 1: Fixed locale, `lang="en-GB"`, Permissions-Policy, contact charset

**Files:**
- Modify: `backend/src/main/resources/application.yml` (under `spring:`)
- Modify: `frontend/index.html:2`
- Modify: `backend/src/main/kotlin/com/licencereclaim/config/SecurityHeadersFilter.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/contact/ContactController.kt:140`
- Create: `backend/src/test/resources/static/index.html` (a 10-line stand-in homepage so `/` resolves in tests)
- Test: `backend/src/test/kotlin/com/licencereclaim/config/SecurityHeadersTest.kt`

- [ ] Add to `application.yml` under `spring:`:
```yaml
  # The public pages are written in British English (guides: <html lang="en-GB">). Without this,
  # Spring's welcome-page view echoed the visitor's Accept-Language as Content-Language on `/`
  # (audit 2026-10-16, C5): an English page said `content-language: de-DE` to a German browser.
  web:
    locale: en_GB
    locale-resolver: fixed
```
- [ ] `frontend/index.html`: `<html lang="en-GB">`.
- [ ] `SecurityHeadersFilter.doFilterInternal`: after Referrer-Policy add `response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()")`.
- [ ] `ContactController.kt:140`: `.contentType(MediaType(MediaType.TEXT_HTML, Charsets.UTF_8))`.
- [ ] Create `backend/src/test/resources/static/index.html`: `<!doctype html><html lang="en-GB"><head><meta charset="UTF-8"><title>test</title><script>document.documentElement.classList.add("app");</script></head><body><div id="root"><main class="static-landing"></main></div></body></html>` (the inline script must match what Task 4 puts in the real file, or `SecurityHeadersTest`'s hash test, which reads the REAL `../frontend/index.html`, is unaffected; this stand-in is only so `/` returns 200).
- [ ] Tests in `SecurityHeadersTest`: (a) `GET / with Accept-Language de-DE` → header `Content-Language` is `en-GB`; (b) every response has `Permissions-Policy` containing `camera=()`; (c) `GET /contact` content type contains `charset=UTF-8`.
- [ ] Run `./gradlew test --tests '*SecurityHeadersTest*' --tests '*ContactFormTest*'`; commit.

### Task 2: Immutable caching for hashed assets and fonts

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/config/StaticAssetCaching.kt`
- Create: `backend/src/test/resources/static/assets/test-asset.js`, `backend/src/test/resources/static/fonts/test-font.woff2` (any bytes)
- Test: `backend/src/test/kotlin/com/licencereclaim/config/StaticAssetCachingTest.kt`

- [ ] Implementation:
```kotlin
@Configuration
class StaticAssetCaching : WebMvcConfigurer {
    override fun addResourceHandlers(registry: ResourceHandlerRegistry) {
        // Vite names every bundle by content hash and the fonts never change under a name, so a
        // browser may keep them for a year (audit 2026-10-16, C6: they shipped with no Cache-Control,
        // ~10 revalidations per return visit). `/` and `/index.html` keep SecurityHeadersFilter's
        // no-cache: no default max-age is set for the rest of static/, which would override it.
        val year = CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic().immutable()
        registry.addResourceHandler("/assets/**").addResourceLocations("classpath:/static/assets/").setCacheControl(year)
        registry.addResourceHandler("/fonts/**").addResourceLocations("classpath:/static/fonts/").setCacheControl(year)
    }
}
```
- [ ] Test: GET `/assets/test-asset.js` → 200, `Cache-Control` equals `max-age=31536000, public, immutable`; GET `/fonts/test-font.woff2` same; GET `/` → `Cache-Control` `no-cache`.
- [ ] Run, commit.

### Task 3: Caddy: zstd, `/index.html` redirect, trailing slashes; `/de` redirect

**Files:**
- Modify: `infra/lightsail/Caddyfile`
- Modify: `backend/src/main/kotlin/com/licencereclaim/guides/GuideController.kt`
- Test: `backend/src/test/kotlin/com/licencereclaim/guides/GuidesApiTest.kt`

- [ ] Caddyfile main block becomes:
```
{$DOMAIN_NAME} {
	encode zstd gzip
	# One URL per page (audit 2026-10-16): the homepage is `/`, never `/index.html`, and no page
	# has a trailing slash. Both used to answer (200 and 404 respectively) instead of redirecting.
	redir /index.html / permanent
	@trailingSlash path_regexp trail ^(/.+)/$
	redir @trailingSlash {re.trail.1} permanent
	reverse_proxy app:8080 {
		header_down -Via
	}
}
```
- [ ] `GuideController`: add
```kotlin
/** `/de` has no page of its own; a visitor who trims a German URL lands on the German pricing guide. */
@GetMapping("/de", "/de/")
fun germanIndex(): ResponseEntity<Void> =
    ResponseEntity.status(HttpStatus.MOVED_PERMANENTLY).location(URI.create(PRICING_DE)).build()
```
- [ ] Test in `GuidesApiTest`: GET `/de` → 301 with `Location: /de/google-workspace-preise`.
- [ ] Run, commit. (Caddy syntax is checked at deploy; `caddy validate` locally if the binary exists, else skip.)

### Task 4: Static landing visible to signed-out visitors; marker cookie

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/config/SecurityHeadersFilter.kt`
- Modify: `frontend/index.html` (inline script, CSS rule, the comment)
- Modify: `frontend/src/landing.test.tsx` ("is hidden before first paint" test)
- Test: `SecurityHeadersTest`

- [ ] In `SecurityHeadersFilter`, inside the `LANDING_PATHS` block, for `GET`:
```kotlin
// The start page's static landing (frontend/index.html) is hidden before first paint only for a
// signed-in browser, which this marker names: it is the one cookie JavaScript may read (the
// session cookie is HttpOnly). Set or cleared on every load of `/`, so it is never stale for
// more than one visit, and a session that predates it is marked on its next load (2026-10-16).
if (request.method == "GET") {
    val signedIn = request.isSignedIn()
    response.addHeader("Set-Cookie", if (signedIn) "$APP_MARKER=1; Path=/; Secure; SameSite=Lax" else "$APP_MARKER=; Max-Age=0; Path=/; Secure; SameSite=Lax")
}
```
with `const val APP_MARKER = "wr_app"`. Note `isSignedIn()` may invalidate a stale session; call it once and reuse for the CSP choice (refactor `isSignedOutLandingPage` to take the boolean).
- [ ] `index.html`: inline script becomes exactly `if(/(?:^|; )wr_app=1(?:;|$)/.test(document.cookie))document.documentElement.classList.add("app");` and the CSS rule `.app .static-landing { display: none; }`. Rewrite the comment above it: the landing is hidden only for a signed-in browser, so a signed-out visitor paints the static copy at once and React swaps in the same text.
- [ ] Recompute the hash: `python3 -c "import hashlib,base64,re;h=open('frontend/index.html').read();s=re.search(r'<script>(.*?)</script>',h,re.S).group(1);print(base64.b64encode(hashlib.sha256(s.encode()).digest()).decode())"` and put it in `INLINE_SCRIPT_HASH` (update its KDoc). Update `backend/src/test/resources/static/index.html` to carry the same script text.
- [ ] `landing.test.tsx`: the "is hidden before first paint" test now asserts the script contains `wr_app=1` and `classList.add("app")`, and a style matches `/\.app\s+\.static-landing\s*\{\s*display:\s*none/`.
- [ ] `SecurityHeadersTest`: signed-in GET `/` → a `Set-Cookie` header starting `wr_app=1;` without `HttpOnly`; signed-out GET `/` → `Set-Cookie` containing `wr_app=;` and `Max-Age=0`; GET `/privacy` → no `wr_app` cookie.
- [ ] Run backend + `npm test`, commit.

### Task 5: Generated sitemap

**Files:**
- Create: `backend/src/main/kotlin/com/licencereclaim/legal/SitemapController.kt`
- Modify: `backend/src/main/kotlin/com/licencereclaim/legal/LegalController.kt` (`Source` gains `updated: LocalDate`)
- Modify: `backend/src/main/kotlin/com/licencereclaim/guides/GuideController.kt` (expose `val all: Collection<Guide>`)
- Delete: `frontend/public/sitemap.xml`
- Modify: `GuidesApiTest` ("every guide is in the sitemap and in llms txt" → use mockMvc)
- Create: `backend/src/test/kotlin/com/licencereclaim/legal/SitemapApiTest.kt`

- [ ] `LegalController.Source(file, description, lang = "en-GB", updated: LocalDate)`; values from git: privacy 2026-10-16 (Task 11 edits it), terms 2026-10-10, support 2026-10-16, dpa 2026-10-16, impressum 2026-10-05. Expose `val sources get() = FILES`.
- [ ] `SitemapController`:
```kotlin
@RestController
class SitemapController(private val guides: GuideController) {
    @GetMapping("/sitemap.xml", produces = [MediaType.APPLICATION_XML_VALUE])
    fun sitemap(): ResponseEntity<String> = ResponseEntity.ok()
        .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
        .body(xml())

    private fun xml(): String {
        val entries = listOf("/" to HOME_UPDATED) +
            guides.all.map { it.path to it.updated } +
            LegalController.FILES.map { (path, source) -> path to source.updated } +
            listOf("/contact" to CONTACT_UPDATED)
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n")
            entries.forEach { (path, date) -> append("<url><loc>${PublicPage.SITE}$path</loc><lastmod>$date</lastmod></url>\n") }
            append("</urlset>\n")
        }
    }
    companion object {
        /** When frontend/index.html's copy last changed. Keep in step when editing it (the audit found the hand-kept XML wrong on six of 14 URLs after eleven days). */
        val HOME_UPDATED: LocalDate = LocalDate.of(2026, 10, 16)
        val CONTACT_UPDATED: LocalDate = LocalDate.of(2026, 10, 16)
    }
}
```
No `changefreq`/`priority` (Google ignores them).
- [ ] Delete `frontend/public/sitemap.xml`. Grep the repo for `sitemap.xml` mentions (README, docs, robots.txt keeps the URL) and fix any that say it is a static file.
- [ ] `SitemapApiTest`: GET `/sitemap.xml` → 200, content type xml; contains exactly 14 `<loc>`; every `GuideController.PATHS` present with `<lastmod>` equal to that guide's `updated`; contains `/privacy`, `/impressum`, `/contact`; contains no `/api/`, `/oauth2/`, `/digest/`; every `lastmod` matches `\d{4}-\d{2}-\d{2}`.
- [ ] Update `GuidesApiTest`'s sitemap/llms test to fetch `/sitemap.xml` via mockMvc (llms part moves to Task 6).
- [ ] Run, commit.

### Task 6: llms.txt behind a controller with charset; generated llms-full.txt

**Files:**
- Move: `frontend/public/llms.txt` → `backend/src/main/resources/llms/llms.txt` (and fix its format)
- Create: `backend/src/main/kotlin/com/licencereclaim/legal/HtmlText.kt`
- Create: `backend/src/main/kotlin/com/licencereclaim/legal/LlmsController.kt`
- Create: `backend/src/test/kotlin/com/licencereclaim/legal/HtmlTextTest.kt`, `LlmsApiTest.kt`

- [ ] Rewrite `llms.txt` to the llmstxt.org shape: `# WorkspaceRadar`, the blockquote, then PROSE (no H2) carrying the "What one scan finds" bullets and the "Facts" bullets (permissions, price, trademark), plus one line `The full text of every guide, in one file: https://workspaceradar.com/llms-full.txt`; then `## Guides` (the seven guides with descriptions), `## Product` (Home, Support, Contact with descriptions), `## Optional` (Privacy policy, Terms of service, Data processing agreement, Impressum, each with a description). Add "(formerly G Suite)" to the blockquote.
- [ ] `HtmlText.plain(html)`: drop `<script>`/`<style>`/`<form>…</form>` blocks; `<li>` → `"- "`; `<tr>` cells joined with ` | `; `<h1>`–`<h3>`, `<p>`, `<div>`, `<tr>`, `<li>`, `<table>` closings → newline(s); strip remaining tags; unescape `&amp; &lt; &gt; &quot; &#39;`; collapse runs of blank lines to one. Unit test with a small HTML fragment including a table and an escaped `&amp;`.
- [ ] `LlmsController`: `/llms.txt` serves the classpath file as `text/plain;charset=UTF-8`, cache 1h. `/llms-full.txt` builds: header (`# WorkspaceRadar — full text`, the blockquote from llms.txt's second line, `Source: https://workspaceradar.com/llms.txt`), then for each guide in `GuideController.all`: `# {headline}`, `Source: {SITE}{path}`, `Language: {lang}`, `Published: {published}`, `Updated: {updated}`, blank, `HtmlText.plain(guide.body { "" })`; then the support page the same way from `LegalController`'s rendered page (`title`, `/support`, `updated`); then a final line `Legal pages (not inlined): /privacy, /terms, /dpa, /impressum`.
- [ ] `LlmsApiTest`: `/llms.txt` → 200, content type contains `charset=UTF-8`, starts with `# WorkspaceRadar`, has `## Optional`, every `GuideController.PATHS` URL in parentheses, no H2 before the first `- [`-list other than the three allowed section names; `/llms-full.txt` → 200, contains every guide headline, contains `Source: https://workspaceradar.com/unused-google-workspace-licenses`, contains no `<`, no `{{`, no `name="users"`, and contains the Business Standard annual price in EN and DE formatting.
- [ ] Remove `frontend/public/llms.txt`; grep docs for its old location. Run, commit.

### Task 7: PublicPage head and footer

**Files:**
- Modify: `backend/src/main/kotlin/com/licencereclaim/legal/PublicPage.kt`
- Test: `LegalPagesApiTest`, `GuidesApiTest`

- [ ] `PublicPage.html` gains `published: LocalDate? = null, updated: LocalDate? = null`. Head additions: `<meta name="twitter:card" content="summary_large_image"/>`, `<meta property="og:image:width" content="1200"/><meta property="og:image:height" content="630"/>`; when `published != null`: `og:type` is `article` and `<meta property="article:published_time" content="$published"/><meta property="article:modified_time" content="${updated ?: published}"/>`, else `website`.
- [ ] Footer after `</main>`: `<footer><p class="legal-note">$note</p></footer>` where `note` is `NOT_AFFILIATED_EN` = `WorkspaceRadar is not affiliated with or endorsed by Google. Google Workspace is a trademark of Google LLC.` (word for word `frontend/src/lib/copy.ts` `NOT_AFFILIATED_NOTE`) and `NOT_AFFILIATED_DE` = `WorkspaceRadar ist nicht mit Google verbunden und wird nicht von Google unterstützt. Google Workspace ist eine Marke von Google LLC.` chosen by `lang.startsWith("de")`. CSS: `.legal-note{font-size:.8rem;color:#666;margin-top:3rem}` and `.dates{font-size:.9rem;color:#555}` (used in Task 8).
- [ ] Tests: `LegalPagesApiTest` every page contains the EN note (Impressum the DE note) and `twitter:card`; a test reads `../frontend/src/lib/copy.ts`, extracts `NOT_AFFILIATED_NOTE = "..."` by regex and asserts it equals `PublicPage.NOT_AFFILIATED_EN`. `GuidesApiTest`: each guide head has `og:type" content="article"` and `article:published_time`.
- [ ] Run, commit.

### Task 8: Guide structured data, `datePublished`, visible dates

**Files:**
- Modify: `Guide.kt` (front matter `published` required, optional `type`), `GuideController.kt` (pass dates), `GuideLocale.kt` (dates line words), all 7 `resources/guides/*.md` (add `published: 2026-10-13`; `type: TechArticle` on unused EN/DE, license-management EN/DE, M365)
- Test: `GuideTest`, `GuidesApiTest`

- [ ] `Guide`: new vals `published: LocalDate`, `schemaType: String` (default `Article`, allowed `Article`/`TechArticle`, else error), `citations: List<String>` = distinct `https://` hrefs in the rendered html whose host is not `workspaceradar.com`, in order.
- [ ] `Guide.body(...)` inserts after the first `</h1>`: `<div class="dates">${locale.datesLine(published, updated)}</div>`, where `GuideLocale.datesLine` gives EN `Published 13 October 2026` or `Published 13 October 2026 · Updated 15 October 2026`; DE `Veröffentlicht am 13. Oktober 2026` / `… · Aktualisiert am 15. Oktober 2026`.
- [ ] `Guide.jsonLd()` emits `{"@context":"https://schema.org","@graph":[org, website, breadcrumb, article]}`:
  - org: `{"@type":"Organization","@id":"https://workspaceradar.com/#organization","name":"WorkspaceRadar","alternateName":"Workspace Radar","url":"https://workspaceradar.com/","logo":{"@type":"ImageObject","url":".../icon-512.png","width":512,"height":512}}`
  - website: `{"@type":"WebSite","@id":"https://workspaceradar.com/#website","url":"https://workspaceradar.com/","name":"WorkspaceRadar","inLanguage":["en-GB","de"],"publisher":{"@id":"...#organization"}}`
  - breadcrumb: `{"@type":"BreadcrumbList","@id":"$SITE$path#breadcrumb","itemListElement":[{"@type":"ListItem","position":1,"name":"WorkspaceRadar","item":"https://workspaceradar.com/"},{"@type":"ListItem","position":2,"name":headline,"item":"$SITE$path"}]}`
  - article: `@type` = schemaType, `@id` = `$SITE$path#article`, headline, description, inLanguage, datePublished, dateModified, `isAccessibleForFree: true`, `mainEntityOfPage: {"@type":"WebPage","@id":"$SITE$path","isPartOf":{"@id":"...#website"},"breadcrumb":{"@id":"$SITE$path#breadcrumb"}}`, `image: {"@type":"ImageObject","url":".../og-image.jpg","width":1200,"height":630}`, `author: {"@id":"...#organization"}`, `publisher: {"@id":"...#organization"}`, `citation: citations` (omit the key when empty), `speakable: {"@type":"SpeakableSpecification","cssSelector":["main > h1","main > p:first-of-type"]}`.
- [ ] `GuideController.serve` passes `published = guide.published, updated = guide.updated` to `PublicPage.html`.
- [ ] `GuideTest`: the `source()` helper gains `published: 2026-10-13`; test that a guide without `published` fails to render; test that `type: TechArticle` appears as `"@type":"TechArticle"` and an unknown type fails; test that `citations` lists the `knowledge.workspace.google.com` link in a body and not a `/support` link; test the dates line in EN and DE including the "same day" form.
- [ ] `GuidesApiTest` parametrised test: parse the `@graph`, find the node whose `@type` is `Article` or `TechArticle`, assert `inLanguage`, `datePublished` = `2026-10-13`, `mainEntityOfPage.@id` = URL; assert an `Organization` with `@id` ending `#organization` and a `BreadcrumbList`; assert the body contains `class="dates"` and `Published` (EN) / `Veröffentlicht` (DE). Assert the five how-to guides are `TechArticle` and the two pricing guides `Article`.
- [ ] Run, commit.

### Task 9: Homepage structured data and copy (index.html + Connect.tsx + landing.ts)

**Files:**
- Modify: `frontend/index.html`, `frontend/src/screens/Connect.tsx`, `frontend/src/lib/landing.ts`, `frontend/src/landing.test.tsx`
- Modify: `backend/src/main/kotlin/com/licencereclaim/legal/SitemapController.kt` `HOME_UPDATED` stays 2026-10-16

- [ ] `<title>`: `Unused Google Workspace licenses, priced in euros — WorkspaceRadar` (66 chars; the test needs `/Google Workspace licenses/i`).
- [ ] Hero paragraph (both files, word for word): `WorkspaceRadar is a read-only app that finds the Google Workspace (formerly G Suite) licences nobody uses and prices each one in euros. Connect your domain and see what idle seats, unassigned licences and an oversized plan cost you, usually under a minute. It cannot remove a licence, and does not offer to.`
- [ ] `landing.ts` FINDINGS: Gemini → `Paid Gemini add-on licences that show no Gemini activity in Workspace apps.`; Security → `Admin accounts without 2-step verification, whether password-strength enforcement is on, and mail forwarded to addresses outside your domain.` (check `docs/FEATURES.md` that the password finding is a domain setting or per-admin; if per-admin, keep `weak passwords` but say `admin accounts with weak passwords`).
- [ ] `Connect.tsx` SCOPES[1] → `See per-account usage counts for Gmail, Drive and Chat, and your domain's total storage`; SCOPES[3] → `See whether Gemini add-ons are used, and whether any account forwards mail outside your domain`. Mirror in `index.html`.
- [ ] Add a paragraph after "We never ask for the contents…" in both: `WorkspaceRadar looks at licences, not at people: it reads whether an account shows activity, never what anyone wrote, read or did.`
- [ ] FAQ (landing.ts + the JSON-LD in index.html + the static copy): idle answer → `From Google's own per-user usage reports: sign-ins, Gmail, Drive and Chat activity, read on four report dates across the last 90 days. A seat is idle when every sampled date shows no activity; a recent sign-in alone doesn't count as use.` (four = `ReclamationCalculator.sampleDates(…, 90).size`; add a backend unit assertion in `ReclamationCalculatorTest` or `GuideTest` that it is 4, with a comment naming the homepage FAQ). Email answer → `No. It reads counts and dates per account, for example whether an account showed any Gmail activity on a sampled day, never the content of email, files, calendars or chats.` Cost answer → `WorkspaceRadar is free for one full scan every 30 days, with every idle seat and its cost shown; no card is needed. WorkspaceRadar Paid costs €5 a month per domain up to 25 licensed users and €15 a month from 26, or €50 and €150 a year, and adds scans at any time, weekly rescans, history, AI seats and exports.`
- [ ] JSON-LD `@graph` in `index.html`, in order: Organization (`@id …#organization`, name, `alternateName: "Workspace Radar"`, url, logo ImageObject 512, `image` og-image, description (the blockquote sentence), `email: "contact@workspaceradar.com"`, `founder: {"@type":"Person","name":"Max Mustermann"}`, `address: {"@type":"PostalAddress","postalCode":"12345","addressLocality":"Erlangen","addressCountry":"DE"}` (no street: the Impressum carries it for the law; aggregators need not), `contactPoint: [{"@type":"ContactPoint","contactType":"customer support","email":"contact@workspaceradar.com","url":"https://workspaceradar.com/contact","availableLanguage":["en","de"]}]`, `knowsAbout: ["Google Workspace licensing","Google Workspace pricing","Google Admin SDK Reports API","SaaS licence reclamation"]`); WebSite (`@id …#website`, name, url, `inLanguage ["en-GB","de"]`, publisher @id); WebPage (`@id …#webpage`, url, name = title, `inLanguage "en-GB"`, `isPartOf`, `about {"@id":"…#app"}`, `dateModified "2026-10-16"`, `speakable {"@type":"SpeakableSpecification","cssSelector":["main.static-landing > h1","main.static-landing > h1 + p"]}`); SoftwareApplication (existing + `@id …#app`, `isAccessibleForFree: true`, `inLanguage ["en-GB","de"]`, `publisher {"@id":"…#organization"}`, `operatingSystem "Web browser"`); FAQPage (existing + `@id …#faq`, `mainEntityOfPage {"@id":"…#webpage"}`). Keep no `offers`/`aggregateRating`.
- [ ] `landing.test.tsx`: `publisher.logo` assertion becomes: find the Organization node, `logo.url === "https://workspaceradar.com/icon-512.png"`, and `appNode.publisher["@id"]` ends with `#organization`; the image-exists loop uses `ld.image` and `org.logo.url`. Add: Organization has `alternateName "Workspace Radar"` and no `sameAs`; WebSite has no `potentialAction`.
- [ ] `npm test && npm run lint`; backend `SecurityHeadersTest` still passes (inline script unchanged since Task 4). Commit.

### Task 10: Guide content, titles, per-year column

**Files:**
- Modify: `GuideLocale.priceTable`, all seven `resources/guides/*.md`
- Test: `GuideTest`, `GuidesApiTest`

- [ ] `priceTable`: add a column after Flexible: EN `Annual plan<br/><small>per user per year</small>` / DE `Jahresvertrag<br/><small>pro Nutzer und Jahr</small>` with `money(it.annualMinor * 12)`. `GuideTest`: the table contains `GuideLocale.EN.money(prices.of(Edition.STANDARD).annualMinor * 12)`.
- [ ] Titles (front matter `title:`, ≤ 60 chars before the suffix) and descriptions (≤ 160):
  - pricing EN: `Google Workspace pricing in euros: cost per user and calculator` / `Google Workspace prices per user in euros, annual and Flexible plans, what each Business edition includes, and a cost calculator. List prices as of October 2026.`
  - pricing DE: `Google Workspace Preise: Kosten pro Nutzer und Rechner` / `Google Workspace Preise pro Nutzer in Euro, Jahresvertrag und flexibler Tarif, was jede Business-Edition enthält, und ein Kostenrechner. Listenpreise, Stand Oktober 2026.`
  - unused EN: `How to find unused Google Workspace licenses` / keep, trimmed to ≤160.
  - unused DE: `Ungenutzte Google Workspace Lizenzen finden` / trim.
  - license-management EN: `Google Workspace license management: assign, remove, reduce` / trim.
  - license-management DE: `Google Workspace Lizenzmanagement: zuweisen, entfernen, senken` / trim.
  - M365: `Microsoft 365 license optimization: find unused licenses` / trim.
- [ ] Pricing EN body: lead ends `These are Google's standard list prices, read from [Google's Ireland pricing page](https://workspace.google.com/intl/en_ie/pricing.html) on {{AS_OF}}. Google Workspace (formerly G Suite) publishes no per-user price for the Enterprise or Frontline editions.` Table note links the same URL. "Annual or Flexible" first sentence → `Google Workspace's annual plan (Google: "Annual/Fixed-Term Plan") is about {{SAVING:standard}}% cheaper per user than its Flexible plan ({{PRICE:starter:annual}} against {{PRICE:starter:flexible}} for Business Starter).` FAQ "Can I reduce licenses on an annual plan?" → `Not during the term. Google's Annual/Fixed-Term Plan lets you add licenses at any time, but the committed number stays on the bill until the renewal date ([Google Admin Help: Reduce user licenses](https://knowledge.workspace.google.com/admin/billing/reduce-user-licenses)). Plan reductions for renewal, or switch to the Flexible Plan when it renews.` Add FAQ `Does Google Workspace have a price for Enterprise or Frontline?` → `No public one. Google sells Enterprise Standard, Enterprise Plus and Frontline through its sales team and resellers, and Business editions stop at {{MAX_USERS}} users.`
- [ ] Pricing DE body: lead starts `Google Workspace (früher G Suite) kostet in den Business-Editionen im Jahresvertrag …`; add after the lead: `Diese Seite behandelt Google Workspace, das Abo für Gmail, Drive, Meet und die Office-Apps. Das kostenlose **Google Unternehmensprofil** (früher Google My Business), der Eintrag in Suche und Maps, ist etwas anderes und kostet nichts.` Source link to `https://workspace.google.com/intl/de/pricing.html` with `Stand {{AS_OF}}`. Same FAQ link (`?hl=de`) and Enterprise FAQ.
- [ ] Unused EN: after the lead, new H2 `Last sign-in or activity: the difference` with the definition pair and the four-column table (Signal | What it measures | What it misses | Where in the Admin console) rows `Last sign-in` and `Apps usage report` including `arrives one to three days late`; lead sentence `check what each person has actually **done**` → `check whether each account shows any activity in Gmail, Drive and Chat over the last 90 days`; step 4 `Check the doubtful ones with the person's manager` → `Confirm doubtful accounts with the team that owns them (leave, part-time, external tools) before acting.`; FAQ 90 days → `This guide uses 90 days as the line, the same window WorkspaceRadar scans; Microsoft's guidance for inactive accounts suggests 90 to 180 days. 90 days covers holidays and most parental leave, and catches a leaver within a quarter. Whatever the line, check accounts that are new, on leave or used only occasionally before you remove anything.`; Gemini FAQ `who holds one, and whether they have used Gemini` → `which accounts hold one, and whether those accounts show any Gemini activity`; add a `Sources:` paragraph with the three `knowledge.workspace.google.com` links (no `?hl=de`) copied from the DE guide.
- [ ] Unused DE: lead `was jede Person … tatsächlich **getan** hat` → `ob jedes Konto in den letzten 90 Tagen überhaupt Aktivität in Gmail, Drive oder Chat zeigt`; step 4 `Klären Sie Zweifelsfälle mit der Führungskraft` → `Klären Sie Zweifelsfälle mit dem Team, zu dem das Konto gehört (Urlaub, Teilzeit, andere Tools)`; Gemini FAQ `Wer hat eine, und hat er Gemini … genutzt?` → `Welche Konten haben eine, und zeigen diese Konten Gemini-Aktivität in den Workspace-Apps?`
- [ ] License-management EN: `Google is explicit that` → `Google's Admin Help ([How licensing works](https://knowledge.workspace.google.com/admin/billing/how-licensing-works)) states that`; first `Google warns that removing a license can lose it` → link `[Assign, remove, and reassign licenses](…)`. DE: the same two inline links with `?hl=de`.
- [ ] M365: step 1 add `In Germany, per-user usage reports are typically subject to works-council co-determination (§ 87 (1) No. 6 BetrVG): agree the purpose and retention before switching this on.`; step 5 `Check doubtful cases with the person's manager` → `Confirm doubtful accounts with the team that owns them before acting.`
- [ ] Bump `updated:` to `2026-10-16` on every edited guide. `GuidesApiTest`: assert the EN pricing page links `workspace.google.com/intl/en_ie/pricing.html` and contains `formerly G Suite`; the DE page contains `Unternehmensprofil`; the EN unused page contains `Sources:` and `knowledge.workspace.google.com`; no guide contains `person's manager`, `Führungskraft`, `each person has actually`. Run, commit.

### Task 11: Legal and support copy

**Files:**
- Modify: `docs/legal/privacy-policy.md` (lines 64, 77: "weekly monitoring"/"Weekly monitoring" → "weekly rescans"/"Weekly rescans"), `docs/legal/data-processing-agreement.md:32` (same), `docs/legal/support.md:52-55` (`Someone marked inactive is actually working.` → `An account marked inactive belongs to someone who is working.`; `Open the person's row` → `Open the account's row`), `LegalController.FILES` impressum description → `Impressum nach § 5 DDG: wer WorkspaceRadar betreibt, mit Anschrift und Kontakt, und welche Angaben das Gesetz verlangt.`
- Test: `LegalPagesApiTest` asserts `/privacy` and `/dpa` contain no `monitoring`; `/support` contains no `person's row`.
- [ ] Also update the "Last updated" line inside `privacy-policy.md` to 16 October 2026 and the DPA's if it has one. Run, commit.

### Task 12: IndexNow key and deploy ping

**Files:**
- Create: `frontend/public/indexnow-key.txt` (one line: `python3 -c "import secrets;print(secrets.token_hex(16))"`)
- Modify: `infra/lightsail/deploy.sh` (after `echo "Deployed $IMAGE"`, before `exit 0`), `infra/lightsail/README.md` (a "Search engines" note)

- [ ] deploy.sh addition:
```bash
  # Tell Bing/Yandex/Naver/Seznam (IndexNow) which public URLs changed: every URL in the live
  # sitemap, keyed by frontend/public/indexnow-key.txt served at /indexnow-key.txt. Best effort.
  if KEY="$(tr -d '[:space:]' < "$ROOT/frontend/public/indexnow-key.txt")" && [[ -n "$KEY" ]]; then
    URLS="$(curl -sSf "https://$LIGHTSAIL_SITE/sitemap.xml" | grep -o '<loc>[^<]*</loc>' | sed 's/<[^>]*>//g' | sed 's/.*/"&"/' | paste -sd, -)"
    if [[ -n "$URLS" ]]; then
      curl -sS -o /dev/null -w "IndexNow: HTTP %{http_code}\n" -X POST https://api.indexnow.org/indexnow \
        -H 'Content-Type: application/json; charset=utf-8' \
        -d "{\"host\":\"$LIGHTSAIL_SITE\",\"key\":\"$KEY\",\"keyLocation\":\"https://$LIGHTSAIL_SITE/indexnow-key.txt\",\"urlList\":[$URLS]}" || true
    fi
  fi
```
with `LIGHTSAIL_SITE="${LIGHTSAIL_SITE:-workspaceradar.com}"` defined near the top. Check how CI calls deploy.sh (`.github/workflows/*.yml`) so the variable has a value there too.
- [ ] Commit.

### Task 13: Docs

- [ ] `docs/SEO-GEO-AUDIT-2026-10-16.md` §8: mark items 3–6 done with the commit range; note what is NOT done (Bing WT, GSC requests, directories are the owner's browser tasks; §7 content expansions deferred).
- [ ] `docs/STATUS.md`: one line under the SEO/next-steps section pointing at the audit.
- [ ] Run the full suites once more: `cd backend && ./gradlew test`, `cd frontend && npm test && npm run lint && npm run build`. Commit.
