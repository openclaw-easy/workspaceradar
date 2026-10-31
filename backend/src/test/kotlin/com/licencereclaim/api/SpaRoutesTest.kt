package com.licencereclaim.api

import com.licencereclaim.analytics.LandingViewFilter
import com.licencereclaim.analytics.RecordingAnalytics
import com.licencereclaim.config.SecurityHeadersFilter
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.test.web.servlet.get
import java.util.UUID

/**
 * C1 (whole-branch review, 2026-10-28): the app's client routes reload, and a briefing email's
 * `/p/{id}` link opens, as the SPA instead of a 404. MockMvc does not follow a forward, so the
 * forward target is asserted, and `/index.html` itself is shown to be the SPA's document.
 */
class SpaRoutesTest : ApiTestBase() {

    private val appPaths = listOf("/home", "/people", "/people/ai", "/activity", "/security", "/settings", "/p/${UUID.randomUUID()}")

    @Test
    fun `every app path is the SPA, with a 200, and is not for search`() {
        for (path in appPaths) {
            val response = mockMvc.get(path) { accept(org.springframework.http.MediaType.TEXT_HTML) }
                .andExpect { status { isOk() } }.andReturn().response
            assertThat(response.forwardedUrl).describedAs(path).isEqualTo("/index.html")
            assertThat(response.getHeader("X-Robots-Tag")).describedAs(path).isEqualTo("noindex, nofollow")
            // The same document as `/`: the same revalidation and the same signed-out policy.
            assertThat(response.getHeader("Cache-Control")).describedAs(path).isEqualTo("no-cache")
            assertThat(response.getHeader("Content-Security-Policy")).describedAs(path).isEqualTo(SecurityHeadersFilter.LANDING_CSP)
        }
        val index = mockMvc.get("/index.html").andExpect { status { isOk() } }.andReturn().response
        assertThat(index.contentAsString).contains("<div id=\"root\">")
    }

    @Test
    fun `signed in, an app path gets the strict policy and the app marker`() {
        val response = mockMvc.get("/people") { signedIn(UUID.randomUUID()) }.andReturn().response
        assertThat(response.getHeader("Content-Security-Policy")).isEqualTo(SecurityHeadersFilter.CSP)
        assertThat(response.getHeaders("Set-Cookie")).anyMatch { it.startsWith("${SecurityHeadersFilter.APP_MARKER}=1") }
    }

    @Test
    fun `an unknown path is still a 404, and nothing deeper than an app path is forwarded`() {
        for (path in listOf("/nope", "/home/x", "/p", "/p/a/b", "/people/ai/x")) {
            val response = mockMvc.get(path).andReturn().response
            assertThat(response.status).describedAs(path).isEqualTo(404)
            assertThat(response.forwardedUrl).describedAs(path).isNull()
        }
    }

    @Test
    fun `the grant endpoint is not an app path, and with actions off it does not exist`() {
        val response = mockMvc.get("/oauth2/grant") { signedIn(UUID.randomUUID()) }.andReturn().response
        assertThat(response.status).isEqualTo(404)
        assertThat(response.forwardedUrl).isNull()
    }

    @Test
    fun `the start page is unchanged and stays indexable`() {
        val response = mockMvc.get("/").andExpect { status { isOk() } }.andReturn().response
        assertThat(response.getHeader("X-Robots-Tag")).isNull()
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-cache")
        assertThat(response.getHeader("Content-Security-Policy")).isEqualTo(SecurityHeadersFilter.LANDING_CSP)
    }

    @Test
    fun `an app path is never counted as a landing view`() {
        val analytics = RecordingAnalytics()
        val filter = LandingViewFilter(analytics)
        for (path in appPaths + "/") {
            val request = MockHttpServletRequest("GET", path).apply {
                serverName = "workspaceradar.com"
                addHeader("Accept", "text/html")
                addHeader("User-Agent", "Mozilla/5.0 (Macintosh) AppleWebKit/537.36 Chrome/141.0 Safari/537.36")
            }
            filter.doFilter(request, MockHttpServletResponse(), MockFilterChain())
        }
        assertThat(analytics.events).describedAs("only `/` is the landing page").hasSize(1)
    }
}
