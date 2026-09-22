package com.licencereclaim

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.io.File

/**
 * "We read; we do not delete." The interface declares no mutating method, but the HTTP client
 * could still reach a mutating endpoint by URL. This fails the build if one appears.
 */
class ArchitectureTest {

    private val mainSources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()

    /**
     * Scoped to the two RESOURCE hosts this product actually reads from --
     * admin.googleapis.com (Directory + Reports) and licensing.googleapis.com (Enterprise
     * License Manager) -- rather than a bare "googleapis.com" substring.
     *
     * Task 16 legitimately POSTs to oauth2.googleapis.com to exchange an authorization code
     * for an access token. That call mutates no Google *resource* -- no user, licence or
     * report is touched, it just trades one opaque token for another -- so it must not trip
     * this guard. A bare "googleapis.com" check would fail the build on that legitimate call.
     * Do not widen this back to "googleapis.com" generally; the OAuth host is deliberately
     * excluded, not an oversight.
     */
    @Test
    fun `no source performs a mutating HTTP call to a resource host`() {
        val resourceHosts = listOf("admin.googleapis.com", "licensing.googleapis.com")
        val offenders = mainSources.filter { file ->
            val text = file.readText()
            listOf(".delete(", ".put(", ".patch(", ".post(").any { it in text } &&
                resourceHosts.any { it in text }
        }
        assertThat(offenders).describedAs("mutating Google call to a resource host").isEmpty()
    }

    @Test
    fun `no source mentions a restricted content scope`() {
        val restricted = listOf("auth/gmail.", "auth/drive", "auth/calendar")
        val offenders = mainSources.filter { file -> restricted.any { it in file.readText() } }
        assertThat(offenders).describedAs("restricted OAuth scope").isEmpty()
    }

    @Test
    fun `no money type uses floating point`() {
        val offenders = mainSources.filter { file ->
            val text = file.readText()
            ("Double" in text || "Float" in text || "BigDecimal" in text) &&
                ("Money" in text || "minor" in text)
        }
        assertThat(offenders).describedAs("floating point in the money path").isEmpty()
    }
}
