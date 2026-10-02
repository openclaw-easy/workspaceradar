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
    )
    fun `each page is public HTML, rendered from docs-legal, with links to the others`(path: String, title: String) {
        val body = mockMvc.get(path).andExpect {
            status { isOk() }
            content { contentTypeCompatibleWith(MediaType.TEXT_HTML) }
            header { exists("Content-Security-Policy") }
        }.andReturn().response.contentAsString

        assertThat(body).startsWith("<!DOCTYPE html>")
        assertThat(body).contains("<title>$title</title>", "<h1>$title</h1>")
        assertThat(body).contains("href=\"/privacy\"", "href=\"/terms\"", "href=\"/support\"", "href=\"/dpa\"", "href=\"/\"")
        assertThat(body).doesNotContain("<!--")
    }

    /** The drafts still hold business and legal decisions nobody has made. Until they're filled
     *  in, a page must say it is a draft and keep out of search results, never pass as final. */
    @Test
    fun `a page with unfilled placeholders says it is a draft and asks not to be indexed`() {
        val body = mockMvc.get("/privacy").andReturn().response.contentAsString

        assertThat(body).contains("<meta name=\"robots\" content=\"noindex\"/>")
        assertThat(body).contains("Draft")
    }

    @Test
    fun `an unknown legal path is a 404, not some other page`() {
        mockMvc.get("/privacy/../etc").andExpect { status { is4xxClientError() } }
        mockMvc.get("/imprint").andExpect { status { isNotFound() } }
    }
}
