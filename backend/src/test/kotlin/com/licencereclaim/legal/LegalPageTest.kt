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

    @Test
    fun `operator values fill their placeholders, and only the unfilled ones keep the page a draft`() {
        val page = LegalPage.render(
            "# Impressum\n\n**{{LEGAL_ENTITY_NAME}}**, {{LEGAL_ENTITY_ADDRESS}}",
            mapOf("LEGAL_ENTITY_ADDRESS" to "Musterstraße 1, 12345 Musterstadt, Germany"),
        )

        assertThat(page.html).contains("Musterstraße 1, 12345 Musterstadt, Germany")
        assertThat(page.placeholders).containsExactly("LEGAL_ENTITY_NAME")
    }

    @Test
    fun `a value is text, never markup`() {
        val page = LegalPage.render("# T\n\n{{LEGAL_ENTITY_NAME}}", mapOf("LEGAL_ENTITY_NAME" to "<script>x</script>"))

        assertThat(page.html).doesNotContain("<script>").contains("&lt;script&gt;")
    }

    @Test
    fun `a conditional placeholder is never filled by a value of the same name`() {
        val page = LegalPage.render("# T\n\n{{IF_VAT_ID: VAT id {{VAT_ID}}}}", mapOf("IF_VAT_ID" to "x", "VAT_ID" to "DE123"))

        assertThat(page.placeholders).contains("IF_VAT_ID")
    }

    @Test
    fun `links between our own pages are followed, links that leave the site are not`() {
        val page = LegalPage.render("# T\n\n[home](/) [support](/support) [g](https://google.com) [p](//evil.example)")

        assertThat(page.html).contains("<a href=\"/\">home</a>", "<a href=\"/support\">support</a>")
        assertThat(page.html).contains("<a rel=\"nofollow\" href=\"https://google.com\">", "<a rel=\"nofollow\" href=\"//evil.example\">")
    }
}
