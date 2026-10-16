package com.licencereclaim.legal

import com.licencereclaim.guides.GuideController
import org.springframework.http.CacheControl
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Duration
import java.time.LocalDate

/**
 * The sitemap, generated from the pages' own dates rather than kept by hand: a guide's `updated`
 * front matter, a legal page's [LegalController.Source.updated], and the two dates below. The
 * hand-kept `frontend/public/sitemap.xml` was wrong on six of fourteen URLs eleven days after launch
 * (audit 2026-10-16, C8), and a search engine that catches one stale `lastmod` ignores them all.
 * No `changefreq` or `priority`: Google ignores both. The signed-in app has no URL of its own.
 */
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
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n")
            entries.forEach { (path, date) -> append("<url><loc>${PublicPage.SITE}$path</loc><lastmod>$date</lastmod></url>\n") }
            append("</urlset>\n")
        }
    }

    companion object {
        /** The day frontend/index.html's copy or structured data last changed. Bump it with every edit there. */
        val HOME_UPDATED: LocalDate = LocalDate.of(2026, 10, 16)

        /** The day the contact page's text (ContactController) last changed. */
        val CONTACT_UPDATED: LocalDate = LocalDate.of(2026, 10, 16)
    }
}
