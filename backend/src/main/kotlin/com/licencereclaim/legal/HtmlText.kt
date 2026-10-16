package com.licencereclaim.legal

/**
 * The plain text of a page this app rendered itself (commonmark output plus [PublicPage]'s
 * markup), for `/llms-full.txt`: one block per line, a blank line between blocks, table rows as
 * `cell | cell`, list items as `- item`. Forms, scripts and styles are dropped whole, because a
 * calculator's inputs are not text anyone should quote. Written for our own regular HTML, not for
 * arbitrary pages.
 */
object HtmlText {

    private val DROP = Regex("""<(script|style|form)\b.*?</\1>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val CELL_END = Regex("""</t[hd]>\s*<t[hd][^>]*>""", RegexOption.IGNORE_CASE)
    private val ITEM = Regex("""<li[^>]*>""", RegexOption.IGNORE_CASE)
    private val BREAK = Regex("""<br\s*/?>""", RegexOption.IGNORE_CASE)
    private val ROW_END = Regex("""</tr>""", RegexOption.IGNORE_CASE)
    private val BLOCK_END = Regex("""</(h[1-6]|p|div|ul|ol|table|blockquote|pre)>""", RegexOption.IGNORE_CASE)
    private val ITEM_END = Regex("""</li>""", RegexOption.IGNORE_CASE)
    private val TAG = Regex("""<[^>]+>""")
    private val SPACES = Regex("""[ \t]+""")
    private val BLANK_LINES = Regex("""\n{3,}""")

    fun plain(html: String): String {
        var t = DROP.replace(html, "")
        t = CELL_END.replace(t, " | ")
        t = ITEM.replace(t, "- ")
        t = BREAK.replace(t, "\n")
        t = ROW_END.replace(t, "\n")
        t = ITEM_END.replace(t, "\n")
        t = BLOCK_END.replace(t, "\n\n")
        t = TAG.replace(t, "")
        t = t.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
        t = t.lines().map { SPACES.replace(it, " ").trim() }.joinToString("\n")
        // A list's items end their own lines; the list's closing tag must not open a second gap.
        t = BLANK_LINES.replace(t, "\n\n")
        return t.trim()
    }
}
