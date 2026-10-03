package com.licencereclaim.legal

import org.slf4j.LoggerFactory
import org.springframework.core.io.ClassPathResource
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.util.Properties

/**
 * The privacy policy, terms, support page and DPA: the three URLs Google requires for a
 * Marketplace listing and OAuth verification, plus the DPA they link to. Also the Impressum
 * that German law (§ 5 DDG) requires of a business website. Public, no session.
 *
 * They're written in `docs/legal/` and copied into the jar by `processResources`; that directory
 * is the only copy, so what's reviewed is what's served. All five are rendered once at startup,
 * and a missing or untitled file stops the app from starting rather than serving a 500 later.
 * Operator details shared by several pages (the address) come from `operator.properties` there.
 */
@RestController
class LegalController {

    private val log = LoggerFactory.getLogger(LegalController::class.java)

    private val operator: Map<String, String> = Properties().apply {
        // A Reader, not an InputStream: Properties would read the stream as ISO-8859-1 and mangle
        // the umlauts in a German address.
        ClassPathResource("legal/operator.properties").inputStream.reader(Charsets.UTF_8).use(::load)
    }.entries.associate { (k, v) -> k.toString() to v.toString().trim() }.filterValues { it.isNotEmpty() }

    private val pages: Map<String, LegalPage> = FILES.mapValues { (_, file) ->
        LegalPage.render(ClassPathResource("legal/$file").getContentAsString(Charsets.UTF_8), operator)
    }

    init {
        pages.filterValues { it.isDraft }.forEach { (path, page) ->
            log.warn("legal page {} is a draft: {} unfilled placeholder(s): {}", path, page.placeholders.size, page.placeholders.joinToString())
        }
    }

    @GetMapping("/privacy", produces = [MediaType.TEXT_HTML_VALUE])
    fun privacy() = serve("/privacy")

    @GetMapping("/terms", produces = [MediaType.TEXT_HTML_VALUE])
    fun terms() = serve("/terms")

    @GetMapping("/support", produces = [MediaType.TEXT_HTML_VALUE])
    fun support() = serve("/support")

    @GetMapping("/dpa", produces = [MediaType.TEXT_HTML_VALUE])
    fun dpa() = serve("/dpa")

    @GetMapping("/impressum", produces = [MediaType.TEXT_HTML_VALUE])
    fun impressum() = serve("/impressum")

    private fun serve(path: String): ResponseEntity<String> {
        val page = pages.getValue(path)
        return ResponseEntity.ok()
            .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic())
            .body(document(page))
    }

    private fun document(page: LegalPage): String {
        // A draft must not pass as the final text, to a reader or to a search engine.
        val robots = if (page.isDraft) "\n<meta name=\"robots\" content=\"noindex\"/>" else ""
        val banner = if (page.isDraft) {
            "<p class=\"draft\"><strong>Draft, not yet in force.</strong> Some details on this page " +
                "have not been filled in yet, shown in double braces.</p>\n"
        } else {
            ""
        }
        return """<!DOCTYPE html>
<html lang="en-GB"><head><meta charset="UTF-8"/><meta name="viewport" content="width=device-width, initial-scale=1"/>$robots
<title>${esc(page.title)}</title>
<style>$STYLE</style></head>
<body>
<nav><a href="/">Home</a> · <a href="/privacy">Privacy</a> · <a href="/terms">Terms</a> · <a href="/support">Support</a> · <a href="/dpa">DPA</a> · <a href="/impressum">Impressum</a></nav>
<main>
$banner${page.html}</main>
</body></html>"""
    }

    private fun esc(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    companion object {
        val FILES = mapOf(
            "/privacy" to "privacy-policy.md",
            "/terms" to "terms-of-service.md",
            "/support" to "support.md",
            "/dpa" to "data-processing-agreement.md",
            "/impressum" to "impressum.md",
        )

        private val STYLE = """
            body{font-family:system-ui,sans-serif;max-width:46rem;margin:0 auto;padding:1.5rem 1rem 4rem;line-height:1.6;color:#1a1a1a;background:#fff}
            nav{font-size:.95rem;margin-bottom:2rem}
            h1{font-size:1.8rem;line-height:1.25}h2{font-size:1.3rem;margin-top:2rem}
            table{border-collapse:collapse;width:100%;display:block;overflow-x:auto}
            th,td{border:1px solid #ccc;padding:.4rem .6rem;text-align:left;vertical-align:top}
            code{font-size:.9em;word-break:break-word}
            .draft{background:#fff4e5;border:1px solid #e0a040;padding:.75rem 1rem;border-radius:4px}
            @media (prefers-color-scheme:dark){body{background:#121212;color:#e8e8e8}a{color:#8ab4f8}th,td{border-color:#444}.draft{background:#3a2a10;border-color:#a07020}}
        """.trimIndent().replace("\n", "")
    }
}
