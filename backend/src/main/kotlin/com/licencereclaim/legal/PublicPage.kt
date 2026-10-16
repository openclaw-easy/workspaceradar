package com.licencereclaim.legal

/**
 * The plain, server-rendered page the public pages share: the legal pages, the contact form and
 * the guides.
 * No JavaScript, so it works for crawlers and for visitors with scripts off, and the CSP
 * (SecurityHeadersFilter) allows its inline style.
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
    ): String {
        require(path.startsWith("/")) { "a public page's path starts with /: $path" }
        require(alternates.isEmpty() || path in alternates.values) { "the alternates of $path must include $path itself" }
        val robots = if (noindex) "\n<meta name=\"robots\" content=\"noindex\"/>" else ""
        val url = SITE + path
        val hreflang = alternates.entries.joinToString("") { (code, href) ->
            "\n<link rel=\"alternate\" hreflang=\"${esc(code)}\" href=\"$SITE$href\"/>"
        }
        val extra = if (head.isEmpty()) "" else "\n$head"
        return """<!DOCTYPE html>
<html lang="${esc(lang)}"><head><meta charset="UTF-8"/><meta name="viewport" content="width=device-width, initial-scale=1"/>$robots
<title>${esc(title)} — WorkspaceRadar</title>
<meta name="description" content="${esc(description)}"/>
${if (canonical) "<link rel=\"canonical\" href=\"$url\"/>\n" else ""}<meta property="og:type" content="website"/><meta property="og:site_name" content="WorkspaceRadar"/>
<meta property="og:title" content="${esc(title)} — WorkspaceRadar"/><meta property="og:description" content="${esc(description)}"/>
${if (canonical) "<meta property=\"og:url\" content=\"$url\"/>" else ""}<meta property="og:image" content="$SITE/og-image.jpg"/>$hreflang$extra
$ICONS
<style>$STYLE</style></head>
<body>
<a class="brand" href="/"><img src="/logo.svg" alt="" width="28" height="28"/>WorkspaceRadar</a>
<nav><a href="/">Home</a> · <a href="/google-workspace-pricing">Pricing guide</a> · <a href="/unused-google-workspace-licenses">Unused licenses</a> · <a href="/google-workspace-license-management">License management</a> · <a href="/microsoft-365-license-optimization">Microsoft 365</a> · <a href="/privacy">Privacy</a> · <a href="/terms">Terms</a> · <a href="/support">Support</a> · <a href="/dpa">DPA</a> · <a href="/impressum">Impressum</a> · <a href="/contact">Contact</a></nav>
<main>
$body</main>
</body></html>"""
    }

    /** The one public origin, as in the generated sitemap (SitemapController) and index.html's canonical link. */
    const val SITE = "https://workspaceradar.com"

    /** The favicon set every page links (frontend/public), so a legal page's tab shows the mark too. */
    const val ICONS = "<link rel=\"icon\" href=\"/favicon.ico\" sizes=\"48x48\"/>" +
        "<link rel=\"icon\" type=\"image/svg+xml\" href=\"/favicon.svg\"/>" +
        "<link rel=\"apple-touch-icon\" href=\"/apple-touch-icon.png\"/>"

    fun esc(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private val STYLE = """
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
        .calc{display:grid;grid-template-columns:repeat(auto-fit,minmax(9rem,1fr));gap:1rem;align-items:end}
        .result{background:#eef2ff;border:1px solid #c7d2fe;padding:1rem 1.25rem;border-radius:8px;margin-top:1.25rem}
        .result p{margin:.4rem 0}
        .cta{display:inline-block;font-weight:600;padding:.7rem 1.2rem;border-radius:8px;background:#4f46e5;color:#fff;text-decoration:none}
        @media (prefers-color-scheme:dark){body{background:#121212;color:#e8e8e8}a{color:#8ab4f8}th,td{border-color:#444}.draft{background:#3a2a10;border-color:#a07020}input,textarea,select{background:#1e1e1e;color:#e8e8e8;border-color:#555}.error{background:#3a1515;border-color:#a33}.hint{color:#aaa}.result{background:#1e1b4b;border-color:#3730a3}.cta{color:#fff}}
    """.trimIndent().replace("\n", "")
}
