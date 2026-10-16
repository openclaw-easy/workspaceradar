package com.licencereclaim.guides

import com.fasterxml.jackson.databind.ObjectMapper
import com.licencereclaim.legal.LegalPage
import com.licencereclaim.legal.PublicPage
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer
import java.time.LocalDate

/**
 * One guide, rendered once at startup from its markdown file in `resources/guides`.
 *
 * The file starts with a front-matter block (`key: value` lines between `---`), then markdown.
 * `published` is the day the guide first went live and `updated` the day its text last changed;
 * both are shown on the page and reported in its structured data and the sitemap.
 * Raw HTML in the markdown is shown as text and javascript:/data: links are dropped, as on the
 * legal pages. Figures are never typed into the prose: placeholders are filled from [GuidePrices],
 * so the guides and the product can't disagree on a price.
 *
 * - Inline, filled before rendering: `{{PRICE:<edition>:<annual|flexible>}}`, `{{SAVING:<edition>}}`
 *   (the annual discount, in per cent), `{{AS_OF}}` and `{{MAX_USERS}}`.
 * - Blocks, each alone in its own paragraph: `{{PRICE_TABLE}}`, `{{CTA}}` and `{{CALCULATOR}}`.
 *   The calculator is filled per request, the rest at startup.
 *
 * Anything else in double braces stops the app from starting, as a broken legal page does.
 */
class Guide private constructor(
    val path: String,
    val locale: GuideLocale,
    val title: String,
    val description: String,
    val updated: LocalDate,
    val published: LocalDate,
    val alternates: Map<String, String>,
    val headline: String,
    private val html: String,
) {
    val hasCalculator: Boolean get() = CALCULATOR in html

    /** The page body; [calculator] replaces the calculator block, if the guide has one. */
    fun body(calculator: () -> String): String =
        if (hasCalculator) html.replace(CALCULATOR, "<div id=\"calculator\">\n${calculator()}</div>\n") else html

    /** Article structured data: what the guide is, in which language, and when it last changed. */
    fun jsonLd(): String {
        val node = linkedMapOf(
            "@context" to "https://schema.org",
            "@type" to "Article",
            "headline" to headline,
            "description" to description,
            "inLanguage" to locale.lang,
            "dateModified" to updated.toString(),
            "mainEntityOfPage" to PublicPage.SITE + path,
            "image" to PublicPage.SITE + "/og-image.jpg",
            "author" to mapOf("@type" to "Organization", "name" to "WorkspaceRadar", "url" to PublicPage.SITE + "/"),
            "publisher" to mapOf(
                "@type" to "Organization",
                "name" to "WorkspaceRadar",
                "url" to PublicPage.SITE + "/",
                "logo" to PublicPage.SITE + "/icon-512.png",
            ),
        )
        // "</" would end the script element early, whatever the JSON says.
        val json = JSON.writeValueAsString(node).replace("</", "<\\/")
        return "<script type=\"application/ld+json\">$json</script>"
    }

    companion object {
        private const val CALCULATOR = "<p>{{CALCULATOR}}</p>"
        private val JSON = ObjectMapper()
        private val FRONT_MATTER = Regex("""\A---\n(.*?)\n---\n""", RegexOption.DOT_MATCHES_ALL)
        private val HEADLINE = Regex("^# (.+)$", RegexOption.MULTILINE)
        private val INLINE = Regex("""\{\{(PRICE|SAVING):([a-z]+)(?::([a-z]+))?}}""")
        private val ANY_PLACEHOLDER = Regex("""\{\{[^}]*}}""")
        private val REQUIRED = listOf("path", "lang", "title", "description", "updated", "published")

        private val extensions = listOf(TablesExtension.create())
        private val parser = Parser.builder().extensions(extensions).build()
        private val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true).build()

        fun render(name: String, source: String, prices: GuidePrices): Guide {
            val text = source.replace("\r\n", "\n")
            val match = requireNotNull(FRONT_MATTER.find(text)) { "guide $name needs a front-matter block between --- lines" }
            val meta = match.groupValues[1].lines().filter { it.isNotBlank() }.associate { line ->
                val (key, value) = line.split(":", limit = 2).also { require(it.size == 2) { "guide $name: bad front-matter line '$line'" } }
                key.trim() to value.trim()
            }
            REQUIRED.forEach { require(!meta[it].isNullOrBlank()) { "guide $name: front matter needs '$it'" } }
            val locale = GuideLocale.entries.firstOrNull { it.lang == meta["lang"] }
                ?: error("guide $name: lang must be one of ${GuideLocale.entries.map { it.lang }}")
            val path = meta.getValue("path")
            require(path.startsWith("/")) { "guide $name: path must start with /" }
            val alternates = meta.filterKeys { it.startsWith("alternate-") }.mapKeys { it.key.removePrefix("alternate-") }

            val markdown = INLINE.replace(text.substring(match.range.last + 1)) { inline(name, it, locale, prices) }
                .replace("{{AS_OF}}", locale.date(prices.asOf))
                .replace("{{MAX_USERS}}", Calculator.MAX_USERS.toString())
            val headline = requireNotNull(HEADLINE.find(markdown)) { "guide $name needs a '# Headline'" }.groupValues[1].trim()

            val html = LegalPage.followInternalLinks(renderer.render(parser.parse(markdown)))
                .replace("<p>{{PRICE_TABLE}}</p>", locale.priceTable(prices))
                .replace("<p>{{CTA}}</p>", cta(locale))
            val left = ANY_PLACEHOLDER.findAll(html).map { it.value }.filter { "<p>$it</p>" != CALCULATOR }.toList()
            require(left.isEmpty()) { "guide $name has unknown or misplaced placeholders: $left" }

            return Guide(
                path = path,
                locale = locale,
                title = meta.getValue("title"),
                description = meta.getValue("description"),
                updated = LocalDate.parse(meta.getValue("updated")),
                published = LocalDate.parse(meta.getValue("published")),
                alternates = alternates,
                headline = headline,
                html = html,
            )
        }

        private fun inline(name: String, m: MatchResult, locale: GuideLocale, prices: GuidePrices): String {
            val (kind, editionKey, plan) = m.destructured
            val edition = Edition.of(editionKey) ?: error("guide $name: unknown edition in ${m.value}")
            return when (kind) {
                "SAVING" -> prices.annualSavingPercent(edition).toString()
                else -> when (plan) {
                    "annual" -> locale.money(prices.of(edition).annualMinor)
                    "flexible" -> locale.money(prices.of(edition).flexibleMinor)
                    else -> error("guide $name: ${m.value} needs :annual or :flexible")
                }
            }
        }

        /** The one call to action: the home page, which explains the permissions before Google's screen does. */
        private fun cta(locale: GuideLocale): String = if (locale == GuideLocale.DE) {
            "<p><a class=\"cta\" href=\"/\">Ungenutzte Lizenzen kostenlos finden</a></p>\n" +
                "<p class=\"hint\">WorkspaceRadar liest nur, ändert nichts und fragt weder nach E-Mail noch nach Karte.</p>\n"
        } else {
            "<p><a class=\"cta\" href=\"/\">Find your unused licenses, free</a></p>\n" +
                "<p class=\"hint\">WorkspaceRadar only reads, changes nothing, and asks for no email and no card.</p>\n"
        }
    }
}
