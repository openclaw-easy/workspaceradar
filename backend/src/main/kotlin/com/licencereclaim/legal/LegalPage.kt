package com.licencereclaim.legal

import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.parser.Parser
import org.commonmark.renderer.html.HtmlRenderer

/**
 * One legal page, rendered from its `docs/legal/` markdown.
 *
 * [placeholders] are the `{{NAME}}` decisions still unmade, in order of first appearance. A page
 * with any is a draft, and [LegalController] says so on the page rather than letting it pass as
 * final. The authoring comment at the top of each file is dropped before anything else, so its
 * own mention of `{{PLACEHOLDER}}` neither reaches the page nor counts.
 *
 * `values` fills a plain `{{NAME}}` from `docs/legal/operator.properties`, so a detail that appears
 * on several pages (the operator's address) is written once. Conditional placeholders such as
 * `{{IF_PAID: …}}` are never filled: they are decisions to make in the text itself.
 */
class LegalPage private constructor(val title: String, val html: String, val placeholders: List<String>) {

    val isDraft: Boolean get() = placeholders.isNotEmpty()

    companion object {
        private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
        private val TITLE = Regex("^# (.+)$", RegexOption.MULTILINE)
        private val PLACEHOLDER = Regex("""\{\{([A-Z][A-Z0-9_]*)""")

        private val extensions = listOf(TablesExtension.create())
        private val parser = Parser.builder().extensions(extensions).build()

        // The files are ours, but they are edited by hand and published to the world: any raw HTML
        // in them is shown as text, and javascript:/data: links are dropped.
        private val renderer = HtmlRenderer.builder().extensions(extensions).escapeHtml(true).sanitizeUrls(true).build()

        fun render(markdown: String, values: Map<String, String> = emptyMap()): LegalPage {
            val source = values.entries.fold(COMMENT.replace(markdown, "")) { text, (name, value) ->
                text.replace("{{$name}}", value)
            }
            val title = requireNotNull(TITLE.find(source)) { "a legal page needs a '# Title' heading" }.groupValues[1].trim()
            val placeholders = PLACEHOLDER.findAll(source).map { it.groupValues[1] }.distinct().toList()
            return LegalPage(title, followInternalLinks(renderer.render(parser.parse(source))), placeholders)
        }

        /**
         * The URL sanitiser marks every link `rel="nofollow"`, which also tells search engines not to
         * follow links between our own pages. Keep it on links that leave the site; drop it on
         * same-site paths ("/support", never "//host", which leaves the site).
         */
        fun followInternalLinks(html: String): String = INTERNAL_NOFOLLOW.replace(html, "<a href=\"/")

        private val INTERNAL_NOFOLLOW = Regex("""<a rel="nofollow" href="/(?!/)""")
    }
}
