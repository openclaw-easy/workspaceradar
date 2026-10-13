package com.licencereclaim.legal

import com.licencereclaim.api.ApiTestBase
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.junit.jupiter.api.Test

/**
 * The four public pages the Marketplace listing and Google's OAuth verification link to. They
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
}
