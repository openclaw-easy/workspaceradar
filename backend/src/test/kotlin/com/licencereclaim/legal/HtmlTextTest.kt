package com.licencereclaim.legal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class HtmlTextTest {

    @Test
    fun `turns a rendered page into readable plain text, one block per line`() {
        val html = """
            <h1>Title &amp; more</h1>
            <p>First <strong>bold</strong> and a <a href="/x">link</a>.</p>
            <ul><li>one</li><li>two &lt;3</li></ul>
            <table><thead><tr><th>A</th><th>B</th></tr></thead><tbody><tr><td>1</td><td>2</td></tr></tbody></table>
            <form class="calc"><label>Users<input name="users"/></label><button>Go</button></form>
            <p>Last.</p>
        """.trimIndent()

        assertThat(HtmlText.plain(html)).isEqualTo(
            """
            Title & more

            First bold and a link.

            - one
            - two <3

            A | B
            1 | 2

            Last.
            """.trimIndent(),
        )
    }

    @Test
    fun `drops scripts and styles entirely and never leaves a tag behind`() {
        val text = HtmlText.plain("<style>p{color:red}</style><script>alert(1)</script><p>a<br/>b</p><div class=\"dates\">Published</div>")

        assertThat(text).isEqualTo("a\nb\n\nPublished")
        assertThat(text).doesNotContain("<", "alert", "color")
    }
}
