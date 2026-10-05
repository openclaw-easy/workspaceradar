package com.licencereclaim.config

import com.licencereclaim.api.ApiTestBase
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
     * The only other origins the page may talk to are Google Analytics', which the start page
     * loads after consent. A new third-party host has to be added here on purpose.
     */
    @Test
    fun `the only third-party hosts in the CSP are Google Analytics'`() {
        val csp = headersOf("/api/v1/session").getHeader("Content-Security-Policy")!!
        val hosts = Regex("""https://[^\s;]+""").findAll(csp).map { it.value }.toSet()

        assertThat(hosts).containsExactlyInAnyOrder(
            "https://www.googletagmanager.com",
            "https://*.google-analytics.com",
            "https://*.analytics.google.com",
            "https://*.googletagmanager.com",
        )
        assertThat(csp.substringAfter("font-src").substringBefore(";").trim()).isEqualTo("'self'")
    }

    /** Seat lists, CSVs and the PDF name employees: never kept in a browser or proxy cache. */
    @Test
    fun `API responses are never cached, the page is left to its own caching`() {
        assertThat(headersOf("/api/v1/session").getHeader("Cache-Control")).isEqualTo("no-store")
        assertThat(headersOf("/api/v1/scans/00000000-0000-0000-0000-000000000000/seats.csv").getHeader("Cache-Control"))
            .isEqualTo("no-store")
        assertThat(headersOf("/").getHeader("Cache-Control")).isNotEqualTo("no-store")
    }
}
