package com.licencereclaim.legal

import com.licencereclaim.api.ApiTestBase
import jakarta.servlet.RequestDispatcher
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.junit.jupiter.api.Test

/**
 * The public legal pages the Marketplace listing and Google's OAuth verification link to. They
 * are served from the real `docs/legal/` files copied into the jar, so these tests also prove
 * the build copies them.
 */
class LegalPagesApiTest : ApiTestBase() {

    @ParameterizedTest
    @CsvSource(
        "/privacy, Privacy Policy",
        "/terms, Terms of Service",
        "/support, Support",
        "/dpa, Data Processing Agreement",
        "/impressum, Impressum",
    )
    fun `each page is public HTML, rendered from docs-legal, with links to the others`(path: String, title: String) {
        val body = mockMvc.get(path).andExpect {
            status { isOk() }
            content { contentTypeCompatibleWith(MediaType.TEXT_HTML) }
            header { exists("Content-Security-Policy") }
        }.andReturn().response.contentAsString

        assertThat(body).startsWith("<!DOCTYPE html>")
        assertThat(body).contains("<title>$title — WorkspaceRadar</title>", "<h1>$title</h1>")
        // The brand travels with every public page: the tab's favicon and the mark beside the name.
        assertThat(body).contains("href=\"/favicon.ico\"", "href=\"/favicon.svg\"", "<img src=\"/logo.svg\"")
        assertThat(body).contains("href=\"/privacy\"", "href=\"/terms\"", "href=\"/support\"", "href=\"/dpa\"", "href=\"/impressum\"", "href=\"/\"")
        assertThat(body).doesNotContain("<!--")
    }

    /** Search engines met these pages with no canonical URL and no description until 2026-10-13,
     *  so Google wrote its own snippet. Each page names itself, never the start page or another. */
    @ParameterizedTest
    @CsvSource("/privacy", "/terms", "/support", "/dpa", "/impressum", "/contact")
    fun `each page states its own canonical URL, a description and a share card`(path: String) {
        val body = mockMvc.get(path).andReturn().response.contentAsString
        val head = body.substringBefore("</head>")

        assertThat(head).contains("<link rel=\"canonical\" href=\"https://workspaceradar.com$path\"/>")
        assertThat(head).contains("<meta property=\"og:url\" content=\"https://workspaceradar.com$path\"/>")
        val description = Regex("<meta name=\"description\" content=\"([^\"]+)\"/>").find(head)?.groupValues?.get(1)
        assertThat(description).describedAs("description of $path").isNotNull().hasSizeBetween(50, 200)
        assertThat(head).contains("<meta property=\"og:description\" content=\"$description\"/>")
        assertThat(Regex("rel=\"canonical\"").findAll(head).count()).isEqualTo(1)
    }

    /** The Impressum is written in German (§ 5 DDG) and was served as `lang="en-GB"` until 2026-10-13. */
    @ParameterizedTest
    @CsvSource("/privacy, en-GB", "/terms, en-GB", "/support, en-GB", "/dpa, en-GB", "/impressum, de")
    fun `each page declares the language it is written in`(path: String, lang: String) {
        assertThat(mockMvc.get(path).andReturn().response.contentAsString).contains("<html lang=\"$lang\">")
    }

    /** Found on the live site, 2026-10-13: a mistyped address showed Spring's "Whitelabel Error Page". */
    @Test
    fun `a browser gets a site page for a missing address, and an API client still gets JSON`() {
        val html = mockMvc.get("/error") {
            requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
            requestAttr(RequestDispatcher.ERROR_REQUEST_URI, "/no-such-page")
            accept(MediaType.TEXT_HTML)
        }.andExpect {
            status { isNotFound() }
            content { contentTypeCompatibleWith(MediaType.TEXT_HTML) }
        }.andReturn().response.contentAsString

        assertThat(html).startsWith("<!DOCTYPE html>").contains("<h1>Page not found</h1>", "href=\"/\"", "noindex")
        assertThat(html).doesNotContain("Whitelabel", "rel=\"canonical\"", "og:url", "/no-such-page")

        mockMvc.get("/error") {
            requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 404)
            accept(MediaType.APPLICATION_JSON)
        }.andExpect {
            status { isNotFound() }
            content { contentTypeCompatibleWith(MediaType.APPLICATION_JSON) }
        }
    }

    @Test
    fun `any other error a browser meets says so without naming the cause`() {
        val html = mockMvc.get("/error") {
            requestAttr(RequestDispatcher.ERROR_STATUS_CODE, 500)
            requestAttr(RequestDispatcher.ERROR_EXCEPTION, IllegalStateException("secret detail"))
            accept(MediaType.TEXT_HTML)
        }.andExpect { status { isInternalServerError() } }.andReturn().response.contentAsString

        assertThat(html).contains("<h1>Something went wrong</h1>").doesNotContain("secret detail", "IllegalStateException", "Whitelabel")
    }

    @Test
    fun `no two pages share a description`() {
        val descriptions = listOf("/privacy", "/terms", "/support", "/dpa", "/impressum", "/contact").map { path ->
            Regex("<meta name=\"description\" content=\"([^\"]+)\"/>")
                .find(mockMvc.get(path).andReturn().response.contentAsString)!!.groupValues[1]
        }
        assertThat(descriptions).doesNotHaveDuplicates()
    }

    /** Every placeholder was filled on 2026-10-05, so Google's verification reviewers and the
     *  Marketplace see final pages. A placeholder added later makes its page a draft again
     *  (banner + noindex, LegalPageTest), and this test says so before it ships. */
    @ParameterizedTest
    @CsvSource("/privacy", "/terms", "/support", "/dpa", "/impressum")
    fun `every page is final, with no draft banner, no noindex and no unfilled placeholder`(path: String) {
        val body = mockMvc.get(path).andReturn().response.contentAsString

        assertThat(body).doesNotContain("noindex", "Draft, not yet in force", "{{")
    }

    @Test
    fun `an unknown legal path is a 404, not some other page`() {
        mockMvc.get("/privacy/../etc").andExpect { status { is4xxClientError() } }
        mockMvc.get("/imprint").andExpect { status { isNotFound() } }
    }

    /** The operator's address is kept once, in docs/legal/operator.properties, and every page
     *  that names the operator shows it, so moving to a business address is a one-line edit. */
    @Test
    fun `the operator address from operator properties appears on the Impressum and the policies`() {
        for (path in listOf("/impressum", "/privacy", "/terms", "/dpa")) {
            val body = mockMvc.get(path).andReturn().response.contentAsString
            assertThat(body).describedAs(path).contains("Musterstraße 1, 12345 Musterstadt")
            assertThat(body).describedAs(path).doesNotContain("{{LEGAL_ENTITY_ADDRESS}}")
        }
    }

    @Test
    fun `the legal pages name the product WorkspaceRadar`() {
        for (path in listOf("/privacy", "/terms")) {
            val body = mockMvc.get(path).andReturn().response.contentAsString
            assertThat(body).describedAs(path).contains("WorkspaceRadar").doesNotContain("{{PRODUCT_NAME}}")
        }
    }

    @Test
    fun `the Impressum names the law it answers to`() {
        val body = mockMvc.get("/impressum").andReturn().response.contentAsString

        assertThat(body).contains("§ 5 DDG")
    }

    /**
     * The name uses the word "Workspace", so every public page says whose product it is not; until
     * 2026-10-16 only the home page did. The English line is the frontend's own constant, read from
     * its source, so the two copies cannot drift apart.
     */
    @Test
    fun `every public page ends with the not-affiliated note in its own language, word for word with the app`() {
        val copy = java.io.File("../frontend/src/lib/copy.ts").readText()
        val fromApp = Regex("NOT_AFFILIATED_NOTE =\\s*\"([^\"]+)\"").find(copy)!!.groupValues[1]
        assertThat(PublicPage.NOT_AFFILIATED_EN).isEqualTo(fromApp)

        for (path in listOf("/privacy", "/terms", "/support", "/dpa", "/contact", "/google-workspace-pricing")) {
            val body = mockMvc.get(path).andReturn().response.contentAsString
            assertThat(body.substringAfter("</main>")).describedAs(path).contains("<footer>", PublicPage.NOT_AFFILIATED_EN)
        }
        for (path in listOf("/impressum", "/de/google-workspace-preise")) {
            assertThat(mockMvc.get(path).andReturn().response.contentAsString.substringAfter("</main>")).describedAs(path)
                .contains("<footer>", PublicPage.NOT_AFFILIATED_DE).doesNotContain(PublicPage.NOT_AFFILIATED_EN)
        }
    }

    @Test
    fun `every public page carries a share card with the image's size`() {
        for (path in listOf("/privacy", "/impressum", "/contact")) {
            val head = mockMvc.get(path).andReturn().response.contentAsString.substringBefore("</head>")
            assertThat(head).describedAs(path).contains(
                "<meta name=\"twitter:card\" content=\"summary_large_image\"/>",
                "<meta property=\"og:image:width\" content=\"1200\"/>",
                "<meta property=\"og:image:height\" content=\"630\"/>",
                "<meta property=\"og:type\" content=\"website\"/>",
            )
        }
    }

    /**
     * The copy is about licences and accounts, never about watching people (docs/SEO-KEYWORDS.md on
     * the name "radar"): the weekly rescan is not "monitoring", and a row belongs to an account.
     */
    @Test
    fun `the legal and support pages speak of rescans and accounts, not of monitoring people`() {
        for (path in listOf("/privacy", "/dpa", "/terms", "/support")) {
            assertThat(mockMvc.get(path).andReturn().response.contentAsString.substringAfter("<main>")).describedAs(path)
                .doesNotContainIgnoringCase("monitoring").doesNotContain("person's row", "Someone marked inactive")
        }
        assertThat(mockMvc.get("/privacy").andReturn().response.contentAsString).contains("Weekly rescans")
    }

    /**
     * Agent step 1 (2026-10-28): the served pages say what the agent keeps and sends, in the words
     * DATA-INVENTORY §2-§4 backs. Whitespace is normalised: the renderer keeps the file's line breaks.
     */
    @ParameterizedTest
    @CsvSource(
        delimiter = '|',
        textBlock = """
        /privacy | Every proposal is decided by you
        /privacy | Names in email are off unless you switch them on
        /privacy | The sign-in session that keeps you signed in is stored in our database
        /privacy | The app changes a licence or a user only when an administrator approves that specific change
        /terms   | weekly rescans with the agent
        /terms   | weekly briefing by email
        /terms   | It changes nothing without your approval.""",
    )
    fun `the privacy policy and terms describe the agent's records and emails`(path: String, sentence: String) {
        val text = mockMvc.get(path).andReturn().response.contentAsString.substringAfter("<main>").replace(Regex("\\s+"), " ")
        assertThat(text).describedAs(path).contains(sentence).doesNotContain("change email")
    }

    /** The Impressum is German; its search-result description was the one English line on the page. */
    @Test
    fun `the Impressum's description is German`() {
        val head = mockMvc.get("/impressum").andReturn().response.contentAsString.substringBefore("</head>")
        assertThat(head).contains("<meta name=\"description\" content=\"Impressum nach § 5 DDG")
    }
}
