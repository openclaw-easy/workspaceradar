package com.licencereclaim.legal

import java.time.LocalDate

/**
 * The plain, server-rendered page the public pages share: the legal pages, the contact form and
 * the guides.
 * No JavaScript, so it works for crawlers and for visitors with scripts off, and the CSP
 * (SecurityHeadersFilter) allows its inline style. Light or dark by the visitor's system
 * setting, in the app's colours ([DARK_GROUND] and the rest).
 */
object PublicPage {

    /**
     * [path] is the page's own path, for its canonical URL; [description] is the snippet a search
     * result shows. Both are required so that a new page can't ship without them.
     *
     * [alternates] are the language versions of the same page as `hreflang` to path, this page
     * included (search engines ignore a set that doesn't name the page itself). [head] is extra
     * markup for the head, such as JSON-LD; the caller escapes it.
     *
     * [canonical] false leaves out the canonical link and `og:url`: an error page is not a page
     * at that address, and naming one would tell a search engine otherwise.
     *
     * [published] makes the page an `article` to a share card, with [updated] (or [published]) as
     * its modified time; without it the page is a plain `website`.
     */
    fun html(
        title: String,
        body: String,
        path: String,
        description: String,
        noindex: Boolean = false,
        lang: String = "en-GB",
        alternates: Map<String, String> = emptyMap(),
        head: String = "",
        canonical: Boolean = true,
        published: LocalDate? = null,
        updated: LocalDate? = null,
    ): String {
        require(path.startsWith("/")) { "a public page's path starts with /: $path" }
        require(alternates.isEmpty() || path in alternates.values) { "the alternates of $path must include $path itself" }
        val robots = if (noindex) "\n<meta name=\"robots\" content=\"noindex\"/>" else ""
        val url = SITE + path
        val hreflang = alternates.entries.joinToString("") { (code, href) ->
            "\n<link rel=\"alternate\" hreflang=\"${esc(code)}\" href=\"$SITE$href\"/>"
        }
        val extra = if (head.isEmpty()) "" else "\n$head"
        val article = if (published == null) {
            "<meta property=\"og:type\" content=\"website\"/>"
        } else {
            "<meta property=\"og:type\" content=\"article\"/><meta property=\"article:published_time\" content=\"$published\"/>" +
                "<meta property=\"article:modified_time\" content=\"${updated ?: published}\"/>"
        }
        val note = if (lang.startsWith("de")) NOT_AFFILIATED_DE else NOT_AFFILIATED_EN
        return """<!DOCTYPE html>
<html lang="${esc(lang)}"><head><meta charset="UTF-8"/><meta name="viewport" content="width=device-width, initial-scale=1"/>
<meta name="color-scheme" content="light dark"/>$robots
<title>${esc(title)} — WorkspaceRadar</title>
<meta name="description" content="${esc(description)}"/>
${if (canonical) "<link rel=\"canonical\" href=\"$url\"/>\n" else ""}$article<meta property="og:site_name" content="WorkspaceRadar"/>
<meta property="og:title" content="${esc(title)} — WorkspaceRadar"/><meta property="og:description" content="${esc(description)}"/>
${if (canonical) "<meta property=\"og:url\" content=\"$url\"/>" else ""}<meta property="og:image" content="$SITE/og-image.jpg"/><meta property="og:image:width" content="1200"/><meta property="og:image:height" content="630"/>
<meta name="twitter:card" content="summary_large_image"/>$hreflang$extra
$ICONS
<style>$STYLE</style></head>
<body>
<a class="brand" href="/"><img src="/logo.svg" alt="" width="28" height="28"/>WorkspaceRadar</a>
<nav><a href="/">Home</a> · <a href="/google-workspace-pricing">Pricing guide</a> · <a href="/unused-google-workspace-licenses">Unused licenses</a> · <a href="/google-workspace-license-management">License management</a> · <a href="/google-workspace-archived-user-license">Archived User license</a> · <a href="/gmail-for-business-pricing">Gmail for business</a> · <a href="/microsoft-365-license-optimization">Microsoft 365</a> · <a href="/privacy">Privacy</a> · <a href="/terms">Terms</a> · <a href="/support">Support</a> · <a href="/dpa">DPA</a> · <a href="/impressum">Impressum</a> · <a href="/contact">Contact</a></nav>
<main>
$body</main>
<footer><p class="legal-note">$note</p></footer>
</body></html>"""
    }

    /**
     * The name uses the word "Workspace", so every public page says plainly whose product it is not
     * (docs/SEO-KEYWORDS.md, the trademark note). Word for word `NOT_AFFILIATED_NOTE` in
     * frontend/src/lib/copy.ts; LegalPagesApiTest reads that file and checks.
     */
    const val NOT_AFFILIATED_EN = "WorkspaceRadar is not affiliated with or endorsed by Google. Google Workspace is a trademark of Google LLC."
    const val NOT_AFFILIATED_DE = "WorkspaceRadar ist nicht mit Google verbunden und wird nicht von Google unterstützt. Google Workspace ist eine Marke von Google LLC."

    /** The one public origin, as in the generated sitemap (SitemapController) and index.html's canonical link. */
    const val SITE = "https://workspaceradar.com"

    /** The favicon set every page links (frontend/public), so a legal page's tab shows the mark too. */
    const val ICONS = "<link rel=\"icon\" href=\"/favicon.ico\" sizes=\"48x48\"/>" +
        "<link rel=\"icon\" type=\"image/svg+xml\" href=\"/favicon.svg\"/>" +
        "<link rel=\"apple-touch-icon\" href=\"/apple-touch-icon.png\"/>"

    fun esc(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /**
     * The dark scheme's colours, the app's own (frontend `src/theme.ts`, its `DARK` scheme): the
     * same slate ground, light indigo links and slate text, so a visitor moving between the app and
     * a guide or the privacy policy stays in one look. `PublicPageTest` reads theme.ts and fails if
     * the ground, the text or the link colour drifts from it. Every pair is 4.5:1 or better
     * (the faintest, muted text on the ground, is 7.3:1); form borders are 3:1 against the field.
     */
    const val DARK_GROUND = "#0b1120"
    const val DARK_TEXT = "#f1f5f9"
    const val DARK_MUTED = "#94a3b8"
    const val DARK_LINK = "#a5b4fc"

    /** `color-scheme` tells the browser too, so its scrollbars and form controls follow. */
    private val DARK_STYLE = ":root{color-scheme:dark}" +
        "body{background:$DARK_GROUND;color:$DARK_TEXT}a{color:$DARK_LINK}.brand{color:inherit}" +
        "th,td{border-color:#334155}" +
        ".draft{background:#2b2110;border-color:#a07020}" +
        "input,textarea,select{background:#131c2e;color:$DARK_TEXT;border-color:#64748b}" +
        ".error{background:#3a1515;border-color:#b33}" +
        ".hint,.dates,.legal-note{color:$DARK_MUTED}" +
        ".result{background:#1e1b4b;border-color:#3730a3}" +
        ".cta,.cta:visited{color:#fff}"

    private val STYLE = """
        :root{color-scheme:light dark}
        body{font-family:system-ui,sans-serif;max-width:46rem;margin:0 auto;padding:1.5rem 1rem 4rem;line-height:1.6;color:#1a1a1a;background:#fff}
        .brand{display:inline-flex;align-items:center;gap:.55rem;font-weight:700;font-size:1.1rem;color:inherit;text-decoration:none;margin-bottom:.75rem}
        .brand img{border-radius:7px}
        nav{font-size:.95rem;margin-bottom:2rem}
        h1{font-size:1.8rem;line-height:1.25}h2{font-size:1.3rem;margin-top:2rem}
        table{border-collapse:collapse;width:100%;display:block;overflow-x:auto}
        th,td{border:1px solid #ccc;padding:.4rem .6rem;text-align:left;vertical-align:top}
        code{font-size:.9em;word-break:break-word}
        .draft{background:#fff4e5;border:1px solid #e0a040;padding:.75rem 1rem;border-radius:4px}
        form{display:grid;gap:1rem;margin-top:1.5rem}
        label{display:grid;gap:.3rem;font-weight:600}
        input,textarea,select{font:inherit;padding:.6rem;border:1px solid #bbb;border-radius:6px;font-weight:400}
        textarea{min-height:10rem}
        button{font:inherit;font-weight:600;padding:.7rem 1.2rem;border:0;border-radius:8px;background:#4f46e5;color:#fff;cursor:pointer;justify-self:start}
        .error{background:#fdecec;border:1px solid #d33;padding:.75rem 1rem;border-radius:4px}
        .hp{position:absolute;left:-10000px;width:1px;height:1px;overflow:hidden}
        .hint{font-size:.9rem;color:#555}
        .dates{font-size:.9rem;color:#555;margin-top:-.5rem}
        .legal-note{font-size:.8rem;color:#666;margin-top:3rem}
        .calc{display:grid;grid-template-columns:repeat(auto-fit,minmax(9rem,1fr));gap:1rem;align-items:end}
        .result{background:#eef2ff;border:1px solid #c7d2fe;padding:1rem 1.25rem;border-radius:8px;margin-top:1.25rem}
        .result p{margin:.4rem 0}
        .cta{display:inline-block;font-weight:600;padding:.7rem 1.2rem;border-radius:8px;background:#4f46e5;color:#fff;text-decoration:none}
        @media (prefers-color-scheme:dark){$DARK_STYLE}
    """.trimIndent().replace("\n", "")
}
