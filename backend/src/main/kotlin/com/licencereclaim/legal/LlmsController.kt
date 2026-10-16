package com.licencereclaim.legal

import com.licencereclaim.guides.GuideController
import org.springframework.core.io.ClassPathResource
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration

/**
 * What an AI assistant reads about this site (llmstxt.org).
 *
 * `/llms.txt` is the hand-written summary in `resources/llms/llms.txt`, served here rather than as
 * a static file so it carries its charset (it contains `€`). Its shape matters: an H1, a blockquote,
 * then prose, then H2 sections that are link lists only. Spec-conformant parsers keep nothing under
 * an H2 but `- [title](url): description` lines, so every fact worth quoting lives in the prose.
 *
 * `/llms-full.txt` is the text of every guide and the support page in one fetch, made from the
 * same rendered HTML the pages serve, so it cannot drift from them (audit 2026-10-16, §4).
 */
@RestController
class LlmsController(private val guides: GuideController, private val legal: LegalController) {

    private val summary: String = ClassPathResource("llms/llms.txt").getContentAsString(Charsets.UTF_8)

    @GetMapping("/llms.txt", produces = ["text/plain;charset=UTF-8"])
    fun llms(): ResponseEntity<String> = text(summary)

    @GetMapping("/llms-full.txt", produces = ["text/plain;charset=UTF-8"])
    fun llmsFull(): ResponseEntity<String> = text(full())

    private fun text(body: String): ResponseEntity<String> = ResponseEntity.ok()
        .contentType(MediaType(MediaType.TEXT_PLAIN, Charsets.UTF_8))
        .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
        .body(body)

    private fun full(): String = buildString {
        append("# WorkspaceRadar — full text\n\n")
        append(summary.lines().first { it.startsWith("> ") }).append("\n\n")
        append("Source: ${PublicPage.SITE}/llms.txt\n\n")
        guides.all.sortedBy { it.path }.forEach { guide ->
            append("# ${guide.headline}\n")
            append("Source: ${PublicPage.SITE}${guide.path}\n")
            append("Language: ${guide.locale.lang}\n")
            append("Published: ${guide.published}\n")
            append("Updated: ${guide.updated}\n\n")
            // The calculator block is a form, filled per request; an empty one is dropped as text anyway.
            append(HtmlText.plain(guide.body { "" })).append("\n\n")
        }
        val support = legal.page("/support")
        append("# ${support.title}\n")
        append("Source: ${PublicPage.SITE}/support\n")
        append("Updated: ${LegalController.FILES.getValue("/support").updated}\n\n")
        append(HtmlText.plain(support.html)).append("\n\n")
        append("Legal pages, not inlined: ${PublicPage.SITE}/privacy, ${PublicPage.SITE}/terms, ${PublicPage.SITE}/dpa, ${PublicPage.SITE}/impressum\n")
    }
}
