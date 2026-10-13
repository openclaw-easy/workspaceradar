package com.licencereclaim.legal

import org.slf4j.LoggerFactory
import org.springframework.core.io.ClassPathResource
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration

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
class LegalController(private val operator: OperatorDetails) {

    private val log = LoggerFactory.getLogger(LegalController::class.java)

    private val pages: Map<String, LegalPage> = FILES.mapValues { (_, source) ->
        LegalPage.render(ClassPathResource("legal/${source.file}").getContentAsString(Charsets.UTF_8), operator.values)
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
            .body(document(path, page))
    }

    private fun document(path: String, page: LegalPage): String {
        // A draft must not pass as the final text, to a reader or to a search engine.
        val banner = if (page.isDraft) {
            "<p class=\"draft\"><strong>Draft, not yet in force.</strong> Some details on this page " +
                "have not been filled in yet, shown in double braces.</p>\n"
        } else {
            ""
        }
        val source = FILES.getValue(path)
        return PublicPage.html(page.title, banner + page.html, path, source.description, noindex = page.isDraft, lang = source.lang)
    }

    /** A page's markdown file, the one-sentence description a search result shows for it, and the
     *  language it is written in (screen readers and search engines read `<html lang>`). */
    data class Source(val file: String, val description: String, val lang: String = "en-GB")

    companion object {
        val FILES = mapOf(
            "/privacy" to Source(
                "privacy-policy.md",
                "What WorkspaceRadar reads from Google Workspace (directory, licences and usage reports, never " +
                    "email or file content), what it keeps, for how long, and how to delete it.",
            ),
            "/terms" to Source(
                "terms-of-service.md",
                "The terms for using WorkspaceRadar, the read-only Google Workspace licence audit: the free scan, " +
                    "the paid plan, and why the savings it shows are estimates, not advice.",
            ),
            "/support" to Source(
                "support.md",
                "Answers on WorkspaceRadar: why idle seats are judged by usage reports rather than last sign-in, " +
                    "why Google says the app can manage licences, the weekly scan, and deleting your data.",
            ),
            "/dpa" to Source(
                "data-processing-agreement.md",
                "The data processing agreement (Art. 28 GDPR) between a Google Workspace customer and " +
                    "WorkspaceRadar, including sub-processors and hosting in the EU (Ireland).",
            ),
            "/impressum" to Source(
                "impressum.md",
                "Impressum (§ 5 DDG): who operates WorkspaceRadar and how to reach them.",
                lang = "de",
            ),
        )
    }
}
