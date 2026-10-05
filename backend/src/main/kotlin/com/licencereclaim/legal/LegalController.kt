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

    private val pages: Map<String, LegalPage> = FILES.mapValues { (_, file) ->
        LegalPage.render(ClassPathResource("legal/$file").getContentAsString(Charsets.UTF_8), operator.values)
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
        val banner = if (page.isDraft) {
            "<p class=\"draft\"><strong>Draft, not yet in force.</strong> Some details on this page " +
                "have not been filled in yet, shown in double braces.</p>\n"
        } else {
            ""
        }
        return PublicPage.html(page.title, banner + page.html, noindex = page.isDraft)
    }

    companion object {
        val FILES = mapOf(
            "/privacy" to "privacy-policy.md",
            "/terms" to "terms-of-service.md",
            "/support" to "support.md",
            "/dpa" to "data-processing-agreement.md",
            "/impressum" to "impressum.md",
        )

    }
}
