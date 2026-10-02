package com.licencereclaim.legal

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

class LegalPageTest {

    @Test
    fun `renders headings, emphasis, lists and tables`() {
        val page = LegalPage.render(
            """
            # Privacy Policy

            Some **bold** text.

            - one
            - two

            | Scope | Why |
            |---|---|
            | `a.readonly` | To list users |
            """.trimIndent(),
        )

        assertThat(page.title).isEqualTo("Privacy Policy")
        assertThat(page.html).contains("<h1>Privacy Policy</h1>", "<strong>bold</strong>", "<li>one</li>")
        assertThat(page.html).contains("<table>", "<th>Scope</th>", "<code>a.readonly</code>")
    }

    @Test
    fun `the authoring comment never reaches the page, and does not count as a placeholder`() {
        val page = LegalPage.render(
            """
            <!--
            DRAFT, not legal advice. Every {{PLACEHOLDER}} is a decision not yet made.
            -->

            # Support

            Write to us.
            """.trimIndent(),
        )

        assertThat(page.html).doesNotContain("DRAFT", "<!--", "PLACEHOLDER")
        assertThat(page.placeholders).isEmpty()
        assertThat(page.isDraft).isFalse()
    }

    @Test
    fun `every unfilled placeholder is listed once, nested ones included, and makes the page a draft`() {
        val page = LegalPage.render(
            """
            # Terms

            **{{PRODUCT_NAME}}** by {{LEGAL_ENTITY_NAME}}. Again: {{PRODUCT_NAME}}.
            {{IF_PAID: we give {{NOTICE_DAYS}} days' notice.}}
            """.trimIndent(),
        )

        assertThat(page.isDraft).isTrue()
        assertThat(page.placeholders).containsExactly("PRODUCT_NAME", "LEGAL_ENTITY_NAME", "IF_PAID", "NOTICE_DAYS")
    }

    @Test
    fun `raw HTML in the markdown is shown as text, never run`() {
        val page = LegalPage.render("# T\n\n<script>alert(1)</script>\n\nHi <img src=x onerror=alert(1)>")

        assertThat(page.html).doesNotContain("<script", "<img")
        assertThat(page.html).contains("&lt;script&gt;")
    }

    @Test
    fun `a javascript link is neutralised, a relative link to another legal page is kept`() {
        val page = LegalPage.render("# T\n\n[bad](javascript:alert(1)) and [DPA](/dpa)")

        assertThat(page.html).doesNotContain("javascript:")
        assertThat(page.html).contains("href=\"/dpa\">DPA</a>")
    }

    @Test
    fun `a page without a top heading is refused rather than served untitled`() {
        val thrown = runCatching { LegalPage.render("Just text.") }.exceptionOrNull()

        assertThat(thrown).isInstanceOf(IllegalArgumentException::class.java)
    }
}
