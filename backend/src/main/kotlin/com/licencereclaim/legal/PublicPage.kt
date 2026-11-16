package com.licencereclaim.legal

import java.time.LocalDate

/**
 * The server-rendered page the public pages share: the legal pages, the contact form, the error
 * pages and the guides. Since 2026-11-11 in the landing page's look: the ink top bar, IBM Plex with
 * serif headings, a footer with every guide and legal page.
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
        val de = lang.startsWith("de")
        val note = if (de) NOT_AFFILIATED_DE else NOT_AFFILIATED_EN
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
<link rel="preload" href="/fonts/ibm-plex-sans-normal-latin.woff2" as="font" type="font/woff2" crossorigin/>
<style>$STYLE</style></head>
<body>
${header(de)}
<main>
$body</main>
${footer(de, note)}
</body></html>"""
    }

    /**
     * The top bar, on the landing page's ink (frontend `brand.ink`): the mark, three guides in the
     * page's language, and the one action. The action goes to the home page, not to Google: the home
     * page explains the permissions before Google's screen does (Guide.cta says the same).
     */
    private fun header(de: Boolean): String {
        val links = (if (de) TOP_GUIDES_DE else TOP_GUIDES_EN).joinToString("") { (href, label) -> "<a href=\"$href\">${esc(label)}</a>" }
        val action = if (de) "Ungenutzte Lizenzen finden" else "Find unused licenses"
        val navLabel = if (de) "Ratgeber" else "Guides"
        return "<header class=\"top\"><div class=\"wrap top-row\">" +
            "<a class=\"brand\" href=\"/\" aria-label=\"WorkspaceRadar\"><img src=\"/logo.svg\" alt=\"\" width=\"30\" height=\"30\"/><span class=\"word\">WorkspaceRadar</span></a>" +
            "<nav class=\"top-nav\" aria-label=\"$navLabel\">$links</nav>" +
            "<a class=\"top-cta\" href=\"/\">${esc(action)}</a></div></header>"
    }

    /** Every guide, and every legal page, which German law wants reachable from every page (§ 5 DDG). */
    private fun footer(de: Boolean, note: String): String {
        val guides = ALL_GUIDES.joinToString("") { (href, label) -> "<li><a href=\"$href\">${esc(label)}</a></li>" }
        val legal = (if (de) LEGAL_DE else LEGAL_EN).joinToString("") { (href, label) -> "<li><a href=\"$href\">${esc(label)}</a></li>" }
        val (guidesHeading, legalHeading) = if (de) "Ratgeber" to "Rechtliches" else "Guides" to "Company"
        return "<footer><div class=\"wrap foot-grid\">" +
            "<div><a class=\"brand\" href=\"/\"><img src=\"/logo.svg\" alt=\"\" width=\"26\" height=\"26\"/>WorkspaceRadar</a></div>" +
            "<nav aria-label=\"$guidesHeading\"><div class=\"foot-h\">$guidesHeading</div><ul class=\"cols\">$guides</ul></nav>" +
            "<nav aria-label=\"$legalHeading\"><div class=\"foot-h\">$legalHeading</div><ul>$legal</ul></nav>" +
            "</div><div class=\"wrap\"><p class=\"legal-note\">$note</p></div></footer>"
    }

    private val TOP_GUIDES_EN = listOf(
        "/google-workspace-pricing" to "Pricing",
        "/unused-google-workspace-licenses" to "Unused licenses",
        "/google-workspace-license-management" to "License management",
    )
    private val TOP_GUIDES_DE = listOf(
        "/de/google-workspace-preise" to "Preise",
        "/de/ungenutzte-google-workspace-lizenzen" to "Ungenutzte Lizenzen",
        "/de/google-workspace-lizenzmanagement" to "Lizenzmanagement",
    )

    /** The guides, as the landing page lists them (frontend `src/lib/landing.ts`, GUIDE_LINKS). */
    private val ALL_GUIDES = listOf(
        "/google-workspace-pricing" to "Google Workspace pricing in euros",
        "/de/google-workspace-preise" to "Google Workspace Preise (Deutsch)",
        "/unused-google-workspace-licenses" to "How to find unused licenses",
        "/google-workspace-license-management" to "Google Workspace license management",
        "/de/google-workspace-lizenzmanagement" to "Google Workspace Lizenzmanagement (Deutsch)",
        "/de/ungenutzte-google-workspace-lizenzen" to "Ungenutzte Google Workspace Lizenzen finden (Deutsch)",
        "/google-workspace-archived-user-license" to "Archived User license: cost and how it works",
        "/de/google-workspace-archivierte-nutzer-lizenz" to "Lizenz für archivierte Nutzer (Deutsch)",
        "/gmail-for-business-pricing" to "Gmail for business pricing",
        "/de/gmail-business-kosten" to "Gmail Business Kosten (Deutsch)",
        "/google-workspace-remove-license" to "Remove a license from a user",
        "/google-workspace-delete-user" to "Delete a user: data and license",
        "/google-workspace-suspended-user" to "Suspended users: billing",
        "/google-workspace-security-checklist" to "Google Workspace security checklist",
        "/google-workspace-vs-gmail" to "Google Workspace vs Gmail",
        "/google-workspace-flexible-vs-annual-plan" to "Flexible vs annual plan",
        "/google-workspace-starter-vs-standard-vs-plus" to "Starter vs Standard vs Plus",
        "/microsoft-365-license-optimization" to "Microsoft 365 license optimization",
    )

    private val LEGAL_EN = listOf(
        "/" to "Home", "/privacy" to "Privacy policy", "/terms" to "Terms of service", "/support" to "Support",
        "/dpa" to "Data processing agreement", "/impressum" to "Impressum", "/contact" to "Contact",
    )
    private val LEGAL_DE = listOf(
        "/" to "Startseite", "/privacy" to "Datenschutz", "/terms" to "Nutzungsbedingungen", "/support" to "Support",
        "/dpa" to "Auftragsverarbeitung", "/impressum" to "Impressum", "/contact" to "Kontakt",
    )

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

    /** The app's dark contained button (theme.ts `DARK_BUTTON`): muted, as the bright indigo glared there (owner, 2026-11-12). */
    const val DARK_BUTTON = "#3d429a"
    const val DARK_BUTTON_HOVER = "#4a50ae"

    /** `color-scheme` tells the browser too, so its scrollbars and form controls follow. */
    private val DARK_STYLE = ":root{color-scheme:dark}" +
        "body{background:$DARK_GROUND;color:$DARK_TEXT}a{color:$DARK_LINK}.brand{color:inherit}" +
        "main p,main li{color:#cbd5e1}main h1,main h2,main h3,main strong{color:$DARK_TEXT}" +
        "th,td{border-color:#273449}th{background:#131c2e;color:#cbd5e1}" +
        ".draft{background:#2b2110;border-color:#a07020}" +
        "input,textarea,select{background:#131c2e;color:$DARK_TEXT;border-color:#64748b}" +
        ".error{background:#3a1515;border-color:#b33}" +
        ".hint,.dates,.legal-note,.foot-h{color:$DARK_MUTED}" +
        ".result{background:#1e1b4b;border-color:#3730a3}" +
        "footer{border-color:#273449}footer a{color:#cbd5e1}" +
        "button{background:$DARK_BUTTON}button:hover{background:$DARK_BUTTON_HOVER}" +
        ".cta{background:$DARK_BUTTON}.cta,.cta:visited{color:#fff}" +
        ".cta-box .cta,.cta-box .cta:visited{background:#fff;color:#4338ca}"

    /**
     * The landing page's look (frontend `Connect.tsx`, `theme.ts`): IBM Plex, self-hosted (font-src
     * 'self'), serif headings, the ink top bar and call-to-action panel (`brand.ink`, the same in both
     * schemes), a slate ground and indigo links.
     */
    private val STYLE = """
        @font-face{font-family:"IBM Plex Sans";font-style:normal;font-weight:400 600;font-display:swap;src:url("/fonts/ibm-plex-sans-normal-latin.woff2") format("woff2")}
        @font-face{font-family:"IBM Plex Serif";font-style:normal;font-weight:500;font-display:swap;src:url("/fonts/ibm-plex-serif-normal-latin-500.woff2") format("woff2")}
        :root{color-scheme:light dark}
        *{box-sizing:border-box}
        body{margin:0;font-family:"IBM Plex Sans",system-ui,-apple-system,"Segoe UI",sans-serif;font-size:1.0625rem;line-height:1.7;color:#0f172a;background:#fff;-webkit-font-smoothing:antialiased}
        a{color:#4338ca;text-underline-offset:2px}
        .wrap{max-width:68rem;margin:0 auto;padding:0 1.25rem}
        .brand{display:inline-flex;align-items:center;gap:.6rem;font-weight:600;font-size:1.05rem;letter-spacing:-.01em;color:inherit;text-decoration:none}
        .brand img{border-radius:7px}
        .top{background:linear-gradient(165deg,#252960 0%,#161939 100%);color:#fff;border-bottom:1px solid rgba(255,255,255,.12)}
        .top-row{display:flex;align-items:center;gap:2rem;min-height:4.25rem}
        .top .brand img{box-shadow:0 0 0 2px rgba(255,255,255,.3)}
        .top-nav{display:flex;gap:1.5rem;margin-left:auto;font-size:.9rem;font-weight:500}
        .top-nav a{color:rgba(255,255,255,.8);text-decoration:none}.top-nav a:hover{color:#fff;text-decoration:underline}
        .top-cta{font-size:.9rem;font-weight:600;color:#fff;text-decoration:none;border:1px solid rgba(255,255,255,.4);border-radius:10px;padding:.45rem .9rem;white-space:nowrap}
        .top-cta:hover{border-color:#fff;background:rgba(255,255,255,.08)}
        main{display:block;max-width:46rem;margin:0 auto;padding:3rem 1.25rem 4rem}
        main h1{font-family:"IBM Plex Serif",Georgia,serif;font-weight:500;font-size:clamp(2rem,4.5vw,2.75rem);line-height:1.15;letter-spacing:-.015em;margin:0 0 1rem}
        main h2{font-family:"IBM Plex Serif",Georgia,serif;font-weight:500;font-size:1.6rem;line-height:1.25;letter-spacing:-.01em;margin:3rem 0 .75rem}
        main h3{font-size:1.15rem;font-weight:600;margin:2rem 0 .5rem}
        main p,main li{color:#334155}main strong{color:#0f172a}
        table{border-collapse:collapse;width:100%;display:block;overflow-x:auto;font-size:.95rem;margin:1.5rem 0;font-variant-numeric:tabular-nums}
        th,td{border:0;border-bottom:1px solid #e2e8f0;padding:.6rem .75rem;text-align:left;vertical-align:top}
        th{background:#f8fafc;color:#334155;font-weight:600;border-bottom-color:#cbd5e1}
        code{font-size:.9em;word-break:break-word}
        .draft{background:#fff4e5;border:1px solid #e0a040;padding:.75rem 1rem;border-radius:8px}
        form{display:grid;gap:1rem;margin-top:1.5rem}
        label{display:grid;gap:.3rem;font-weight:600}
        input,textarea,select{font:inherit;padding:.6rem;border:1px solid #94a3b8;border-radius:8px;font-weight:400}
        textarea{min-height:10rem}
        button{font:inherit;font-weight:600;padding:.7rem 1.2rem;border:0;border-radius:10px;background:#4f46e5;color:#fff;cursor:pointer;justify-self:start}
        button:hover{background:#4338ca}
        .error{background:#fdecec;border:1px solid #d33;padding:.75rem 1rem;border-radius:8px}
        .hp{position:absolute;left:-10000px;width:1px;height:1px;overflow:hidden}
        .hint{font-size:.9rem;color:#64748b}
        .dates{font-size:.9rem;color:#64748b;margin:-.25rem 0 1.5rem}
        .calc{display:grid;grid-template-columns:repeat(auto-fit,minmax(9rem,1fr));gap:1rem;align-items:end}
        .result{background:#eef2ff;border:1px solid #c7d2fe;padding:1rem 1.25rem;border-radius:12px;margin-top:1.25rem}
        .result p{margin:.4rem 0}
        .cta{display:inline-block;font-weight:600;padding:.75rem 1.3rem;border-radius:10px;background:#4f46e5;color:#fff;text-decoration:none}
        .cta-box{background:linear-gradient(165deg,#252960 0%,#161939 100%);border-radius:18px;padding:1.75rem 2rem;margin:3rem 0}
        .cta-box p{margin:0}.cta-box .hint{color:rgba(255,255,255,.78);margin-top:1rem;font-size:.95rem}
        .cta-box .cta{background:#fff;color:#4338ca;box-shadow:0 10px 30px -12px rgba(0,0,0,.6)}
        footer{border-top:1px solid #e2e8f0;padding:3rem 0 2rem}
        .foot-grid{display:grid;grid-template-columns:1fr 2fr 1fr;gap:2rem}
        .foot-h{font-weight:600;font-size:.875rem;margin-bottom:.75rem;color:#64748b}
        footer ul{list-style:none;margin:0;padding:0;display:grid;gap:.45rem;font-size:.9rem}
        footer ul.cols{grid-template-columns:1fr 1fr;column-gap:2rem}
        footer a{color:#334155;text-decoration:none}footer a:hover{text-decoration:underline}
        .legal-note{font-size:.8rem;color:#64748b;margin-top:2.5rem}
        @media (max-width:52rem){.top-nav{display:none}.top-row{justify-content:space-between}.foot-grid{grid-template-columns:1fr}footer ul.cols{grid-template-columns:1fr}.cta-box{padding:1.5rem}}
        @media (max-width:28rem){.wrap{padding:0 1rem}.top-row{gap:.75rem}.top .word{display:none}.top-cta{font-size:.85rem;padding:.4rem .8rem}}
        @media (prefers-color-scheme:dark){$DARK_STYLE}
    """.trimIndent().replace("\n", "")

}
