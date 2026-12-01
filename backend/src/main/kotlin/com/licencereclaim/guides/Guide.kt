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
 * both are shown on the page and reported in its structured data and the sitemap. `type` is
 * `TechArticle` for a how-to guide; the default is `Article`.
 * Raw HTML in the markdown is shown as text and javascript:/data: links are dropped, as on the
 * legal pages. Figures are never typed into the prose: placeholders are filled from [GuidePrices],
 * so the guides and the product can't disagree on a price.
 *
 * - Inline, filled before rendering: `{{PRICE:<edition>:<annual|flexible>}}`, `{{SAVING:<edition>}}`
 *   (the annual discount, in per cent), `{{COST:<edition>:<annual|flexible>:<users>:<month|year>}}`
 *   (what that many users cost, for the worked examples), `{{AS_OF}}`, `{{AS_OF_YEAR}}` and
 *   `{{MAX_USERS}}`. `{{AS_OF_YEAR}}` is also filled in the title and description, so a year in a
 *   title is the year the prices were confirmed, never a typed one that goes stale.
 * - Blocks, each alone in its own paragraph: `{{PRICE_TABLE}}`, `{{CTA}}` and `{{CALCULATOR}}`.
 *   The calculator is filled per request, the rest at startup. `{{CTA}}` may appear more than once;
 *   the optional front-matter key `cta` replaces its button text for that guide, so a page can name
 *   what the scan finds for its own reader (only a thing the product really shows: Rule 9).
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
    /** `Article`, or `TechArticle` for a how-to guide (front matter `type`). */
    val schemaType: String,
    private val html: String,
) {
    val hasCalculator: Boolean get() = CALCULATOR in html

    /** The external pages the guide links, once each, in order: its sources, cited in the structured data. */
    val citations: List<String> = EXTERNAL_LINK.findAll(html).map { it.groupValues[1] }
        .filterNot { it.startsWith(PublicPage.SITE) }.distinct().toList()

    /**
     * The page body: the dates line under the headline, and [calculator] in place of the calculator
     * block, if the guide has one.
     */
    fun body(calculator: () -> String): String {
        val dated = html.replaceFirst("</h1>\n", "</h1>\n<div class=\"dates\">${locale.datesLine(published, updated)}</div>\n")
        return if (hasCalculator) dated.replace(CALCULATOR, "<div id=\"calculator\">\n${calculator()}</div>\n") else dated
    }

    /**
     * Structured data, as one graph: the organisation (once, by id, so every page's copy merges
     * into one entity), the site, the breadcrumb trail, and the article itself with its dates,
     * its sources and the passage a reader is pointed at first. No `offers`, no rating: nothing
     * this page can't evidence (Rule 9). `sameAs` lists only profiles that exist ([SAME_AS]).
     */
    fun jsonLd(): String {
        val site = PublicPage.SITE
        val url = site + path
        val organization = mapOf("@id" to ORGANIZATION_ID)
        val article = linkedMapOf<String, Any>(
            "@type" to schemaType,
            "@id" to "$url#article",
            "headline" to headline,
            "description" to description,
            "inLanguage" to locale.lang,
            "datePublished" to published.toString(),
            "dateModified" to updated.toString(),
            "isAccessibleForFree" to true,
            "mainEntityOfPage" to mapOf(
                "@type" to "WebPage",
                "@id" to url,
                "isPartOf" to mapOf("@id" to WEBSITE_ID),
                "breadcrumb" to mapOf("@id" to "$url#breadcrumb"),
            ),
            "image" to mapOf("@type" to "ImageObject", "url" to "$site/og-image.jpg", "width" to 1200, "height" to 630),
            "author" to organization,
            "publisher" to organization,
        )
        if (citations.isNotEmpty()) article["citation"] = citations
        article["speakable"] = mapOf("@type" to "SpeakableSpecification", "cssSelector" to listOf("main > h1", "main > p:first-of-type"))
        val graph = listOf(
            linkedMapOf(
                "@type" to "Organization",
                "@id" to ORGANIZATION_ID,
                "name" to "WorkspaceRadar",
                "alternateName" to "Workspace Radar",
                "url" to "$site/",
                "sameAs" to SAME_AS,
                "logo" to mapOf("@type" to "ImageObject", "url" to "$site/icon-512.png", "width" to 512, "height" to 512),
            ),
            linkedMapOf(
                "@type" to "WebSite",
                "@id" to WEBSITE_ID,
                "url" to "$site/",
                "name" to "WorkspaceRadar",
                "inLanguage" to GuideLocale.entries.map { it.lang },
                "publisher" to organization,
            ),
            linkedMapOf(
                "@type" to "BreadcrumbList",
                "@id" to "$url#breadcrumb",
                "itemListElement" to listOf(
                    mapOf("@type" to "ListItem", "position" to 1, "name" to "WorkspaceRadar", "item" to "$site/"),
                    mapOf("@type" to "ListItem", "position" to 2, "name" to headline, "item" to url),
                ),
            ),
            article,
        )
        val node = linkedMapOf("@context" to "https://schema.org", "@graph" to graph)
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
        private val COST = Regex("""\{\{COST:([a-z]+):([a-z]+):(\d+):([a-z]+)}}""")
        private val ANY_PLACEHOLDER = Regex("""\{\{[^}]*}}""")
        private val REQUIRED = listOf("path", "lang", "title", "description", "updated", "published")
        private val SCHEMA_TYPES = setOf("Article", "TechArticle")
        private val EXTERNAL_LINK = Regex("""<a (?:rel="nofollow" )?href="(https://[^"]+)"""")

        /** The ids every page's structured data shares, so the copies merge into one entity. frontend/index.html uses the same. */
        const val ORGANIZATION_ID = PublicPage.SITE + "/#organization"

        /**
         * The organisation's real third-party profiles, so engines merge them into this entity. Only pages
         * that exist and name WorkspaceRadar (Rule 9): the Findly.tools listing, the open-data repository,
         * its Hugging Face, Zenodo and Kaggle copies, the Wikidata item, the SaaSHub listing (approved
         * 2026-10-25) and the Google Workspace Marketplace listing (live 2026-11-10). frontend/index.html
         * carries the same list; landing.test.tsx and GuideTest pin both. Add AlternativeTo when its page is public.
         */
        val SAME_AS = listOf(
            "https://findly.tools/workspaceradar",
            "https://github.com/OWNER/workspaceradar-open-data",
            "https://huggingface.co/datasets/OWNER/google-workspace-list-prices-eur",
            "https://doi.org/10.5281/zenodo.23625450",
            "https://www.kaggle.com/datasets/OWNER/google-workspace-list-prices-in-eur-2026",
            "https://www.wikidata.org/wiki/Q141841196",
            "https://www.saashub.com/workspaceradar",
            "https://workspace.google.com/marketplace/app/workspaceradar/914438602226",
            "https://www.crunchbase.com/organization/workspaceradar",
            // The company page (2026-11-11). The public URL only, never an /admin/ one.
            "https://www.linkedin.com/company/workspaceradar/",
            "https://www.g2.com/products/workspaceradar/reviews",
            "https://www.capterra.com/p/10285715/WorkspaceRadar/",
            // The Product Hunt page (launched 2026-12-02).
            "https://www.producthunt.com/products/workspaceradar",
        )
        const val WEBSITE_ID = PublicPage.SITE + "/#website"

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
            val schemaType = meta["type"] ?: "Article"
            require(schemaType in SCHEMA_TYPES) { "guide $name: type must be one of $SCHEMA_TYPES, not '$schemaType'" }
            val alternates = meta.filterKeys { it.startsWith("alternate-") }.mapKeys { it.key.removePrefix("alternate-") }

            val year = prices.asOf.year.toString()
            val markdown = INLINE.replace(text.substring(match.range.last + 1)) { inline(name, it, locale, prices) }
                .let { COST.replace(it) { m -> cost(name, m, locale, prices) } }
                .replace("{{AS_OF}}", locale.date(prices.asOf))
                .replace("{{AS_OF_YEAR}}", year)
                .replace("{{MAX_USERS}}", Calculator.MAX_USERS.toString())
            val headline = requireNotNull(HEADLINE.find(markdown)) { "guide $name needs a '# Headline'" }.groupValues[1].trim()

            val html = LegalPage.followInternalLinks(renderer.render(parser.parse(markdown)))
                .replace("<p>{{PRICE_TABLE}}</p>", locale.priceTable(prices))
                .replace("<p>{{CTA}}</p>", cta(locale, meta["cta"]))
            val left = ANY_PLACEHOLDER.findAll(html).map { it.value }.filter { "<p>$it</p>" != CALCULATOR }.toList()
            require(left.isEmpty()) { "guide $name has unknown or misplaced placeholders: $left" }

            return Guide(
                path = path,
                locale = locale,
                title = meta.getValue("title").replace("{{AS_OF_YEAR}}", year),
                description = meta.getValue("description").replace("{{AS_OF_YEAR}}", year),
                updated = LocalDate.parse(meta.getValue("updated")),
                published = LocalDate.parse(meta.getValue("published")),
                alternates = alternates,
                headline = headline,
                schemaType = schemaType,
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

        /** `{{COST:standard:annual:10:month}}`: ten Business Standard users on the annual plan, per month, from the same table. */
        private fun cost(name: String, m: MatchResult, locale: GuideLocale, prices: GuidePrices): String {
            val (editionKey, plan, users, period) = m.destructured
            val edition = Edition.of(editionKey) ?: error("guide $name: unknown edition in ${m.value}")
            val perUser = when (plan) {
                "annual" -> prices.of(edition).annualMinor
                "flexible" -> prices.of(edition).flexibleMinor
                else -> error("guide $name: ${m.value} needs :annual or :flexible")
            }
            val months = when (period) {
                "month" -> 1
                "year" -> 12
                else -> error("guide $name: ${m.value} needs :month or :year")
            }
            val count = users.toInt()
            require(count in 1..Calculator.MAX_USERS) { "guide $name: ${m.value} must name 1 to ${Calculator.MAX_USERS} users" }
            return locale.money(perUser * count * months)
        }

        /**
         * The call to action, in the ink panel (PublicPage's `.cta-box`): the home page, which explains the permissions
         * before Google's screen does. [label] is the guide's own button text (front matter `cta`), escaped as text.
         */
        private fun cta(locale: GuideLocale, label: String?): String = if (locale == GuideLocale.DE) {
            "<div class=\"cta-box\">\n<p><a class=\"cta\" href=\"/\">${escape(label ?: "Ungenutzte Lizenzen kostenlos finden")}</a></p>\n" +
                "<p class=\"hint\">WorkspaceRadar ändert nichts ohne Ihre Freigabe der einzelnen Änderung und fragt weder nach E-Mail noch nach Karte.</p>\n</div>\n"
        } else {
            "<div class=\"cta-box\">\n<p><a class=\"cta\" href=\"/\">${escape(label ?: "Find your unused licenses, free")}</a></p>\n" +
                "<p class=\"hint\">WorkspaceRadar changes nothing without your approval of that specific change, and asks for no email and no card.</p>\n</div>\n"
        }

        private fun escape(text: String): String =
            text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }
}
