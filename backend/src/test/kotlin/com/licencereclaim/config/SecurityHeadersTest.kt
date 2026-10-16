package com.licencereclaim.config

import com.licencereclaim.api.ApiTestBase
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.test.web.servlet.get
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** Audit B18: the headers every response carries, whatever sits in front of the app. */
class SecurityHeadersTest : ApiTestBase() {

    private fun headersOf(path: String) = mockMvc.get(path).andReturn().response

    @Test
    fun `every response forbids sniffing, framing and plain-http reuse`() {
        val response = headersOf("/api/v1/session")
        assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff")
        assertThat(response.getHeader("X-Frame-Options")).isEqualTo("DENY")
        assertThat(response.getHeader("Strict-Transport-Security")).startsWith("max-age=")
        assertThat(response.getHeader("Referrer-Policy")).isEqualTo("same-origin")
        assertThat(response.getHeader("Content-Security-Policy"))
            .contains("default-src 'self'", "frame-ancestors 'none'", "object-src 'none'")
            .doesNotContain("'unsafe-eval'")
    }

    /**
     * The CSP allows the page's one inline script by hash, not with 'unsafe-inline'. If
     * index.html's inline script changes and this hash does not, the page's JS-only styling
     * silently stops -- this fails first.
     */
    @Test
    fun `the CSP allows exactly the inline scripts index html carries, by hash`() {
        val html = File("../frontend/index.html").readText()
        val inline = Regex("""<script>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).findAll(html).map { it.groupValues[1] }.toList()
        assertThat(inline).describedAs("guard the guard: the page has an inline script").isNotEmpty()

        val csp = headersOf("/api/v1/session").getHeader("Content-Security-Policy")!!
        inline.forEach { script ->
            val hash = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(script.toByteArray()))
            assertThat(csp).contains("'sha256-$hash'")
        }
        assertThat(csp.substringAfter("script-src").substringBefore(";")).doesNotContain("'unsafe-inline'")
    }

    /**
     * Google Analytics' hosts are allowed in exactly one document: the start page as a signed-out
     * visitor loads it, where GA runs after consent. The signed-in app (the same `/`), the API and
     * every other page keep 'self' only, so an injection there can never reach Google's hosts.
     */
    @Test
    fun `only the signed-out start page may reach Google Analytics, and only its hosts`() {
        val landing = headersOf("/").getHeader("Content-Security-Policy")!!
        val hosts = Regex("""https://[^\s;]+""").findAll(landing).map { it.value }.toSet()
        assertThat(hosts).containsExactlyInAnyOrder(
            "https://www.googletagmanager.com",
            "https://*.google-analytics.com",
            "https://*.analytics.google.com",
            "https://*.googletagmanager.com",
        )

        // The two policies share one URL, so the page is never reused from a cache without asking.
        assertThat(headersOf("/").getHeader("Cache-Control")).isEqualTo("no-cache")
        assertThat(headersOf("/").getHeader("Vary")).contains("Cookie")

        val signedInApp = mockMvc.get("/") { signedIn(java.util.UUID.randomUUID()) }.andReturn().response.getHeader("Content-Security-Policy")!!
        for (csp in listOf(signedInApp, headersOf("/api/v1/session").getHeader("Content-Security-Policy")!!, headersOf("/privacy").getHeader("Content-Security-Policy")!!)) {
            assertThat(csp).doesNotContain("https://")
            assertThat(csp).isEqualTo(SecurityHeadersFilter.CSP)
        }
    }

    /**
     * The API refuses a sign-in older than [com.licencereclaim.api.MAX_SESSION_AGE]. An admin back
     * after that is shown the start page, so it must get the start page's policy, or its consent
     * banner could never load Google Analytics.
     */
    @Test
    fun `a session past its absolute lifetime gets the start page's policy, like any signed-out visitor`() {
        val tenantId = java.util.UUID.randomUUID()
        val stale = java.time.Instant.now().minus(com.licencereclaim.api.MAX_SESSION_AGE).minusSeconds(60)

        val csp = mockMvc.get("/") { signedIn(tenantId, stale) }.andReturn().response.getHeader("Content-Security-Policy")
        assertThat(csp).isEqualTo(SecurityHeadersFilter.LANDING_CSP)
        mockMvc.get("/api/v1/session") { signedIn(tenantId, stale) }.andExpect { status { isUnauthorized() } }
    }

    /** Seat lists, CSVs and the PDF name employees: never kept in a browser or proxy cache. */
    @Test
    fun `API responses are never cached, the page is left to its own caching`() {
        assertThat(headersOf("/api/v1/session").getHeader("Cache-Control")).isEqualTo("no-store")
        assertThat(headersOf("/api/v1/scans/00000000-0000-0000-0000-000000000000/seats.csv").getHeader("Cache-Control"))
            .isEqualTo("no-store")
        assertThat(headersOf("/").getHeader("Cache-Control")).isNotEqualTo("no-store")
    }

    /**
     * Audit 2026-10-16 (C5): Spring's welcome-page view echoed the visitor's Accept-Language as the
     * start page's Content-Language, so an English page told a German browser `de-DE`. The locale is
     * fixed to the language the public pages are written in (application.yml, spring.web.locale).
     */
    @Test
    fun `the start page says it is British English whatever language the browser asks for`() {
        val response = mockMvc.get("/") { header("Accept-Language", "de-DE,de;q=0.9") }.andReturn().response
        assertThat(response.status).isEqualTo(200)
        assertThat(response.getHeader("Content-Language")).isEqualTo("en-GB")
    }

    @Test
    fun `every response declines the browser features this app never uses`() {
        for (path in listOf("/api/v1/session", "/privacy", "/")) {
            assertThat(headersOf(path).getHeader("Permissions-Policy")).describedAs(path).contains("camera=()", "microphone=()", "geolocation=()")
        }
    }

    /** `/contact` was the one public page served as bare `text/html`, without its charset. */
    @Test
    fun `the contact page names its charset like every other public page`() {
        assertThat(headersOf("/contact").contentType).contains("charset=UTF-8")
        assertThat(headersOf("/privacy").contentType).contains("charset=UTF-8")
    }

    /**
     * The start page's static landing is hidden before first paint only for a signed-in browser,
     * which this one readable cookie names (the session cookie is HttpOnly). It is set or cleared on
     * every load of `/`, so a session from before the marker existed is marked on its next load.
     */
    @Test
    fun `a signed-in load of the start page sets the app marker, a signed-out one clears it`() {
        val signedIn = mockMvc.get("/") { signedIn(java.util.UUID.randomUUID()) }.andReturn().response.getHeaders("Set-Cookie")
        assertThat(signedIn).anySatisfy { assertThat(it).startsWith("wr_app=1;").contains("Path=/", "Secure", "SameSite=Lax").doesNotContain("HttpOnly") }

        val signedOut = headersOf("/").getHeaders("Set-Cookie")
        assertThat(signedOut).anySatisfy { assertThat(it).startsWith("wr_app=;").contains("Max-Age=0") }

        assertThat(headersOf("/privacy").getHeaders("Set-Cookie")).noneMatch { it.startsWith("wr_app") }
        assertThat(headersOf("/api/v1/session").getHeaders("Set-Cookie")).noneMatch { it.startsWith("wr_app") }
    }
}
