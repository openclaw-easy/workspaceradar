package com.licencereclaim

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/**
 * "We read; we do not delete." The interface declares no mutating method, but the HTTP client
 * could still reach a mutating endpoint by URL. This fails the build if one appears.
 */
class ArchitectureTest {

    private val mainSources = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }.toList()

    /**
     * `File(...).walkTopDown()` over a non-existent or wrong path silently yields an empty
     * sequence -- nothing pins this test's working directory, so a moved or misconfigured
     * source root would make every check below pass vacuously on an empty set, and the guard
     * would be trusted precisely because the build is green. Fail loudly instead: assert the
     * scan actually found real, known source before trusting what it did or didn't find in it.
     */
    @BeforeEach
    fun `the source scan is not silently empty`() {
        assertThat(mainSources).describedAs("src/main/kotlin scan").isNotEmpty()
        assertThat(mainSources.map { it.name })
            .describedAs("known file the scan must find")
            .contains("HttpGoogleWorkspaceClient.kt")
    }

    /**
     * Denies by default: this looks for "googleapis.com" generally, after first subtracting
     * "oauth2.googleapis.com" from the text. Task 16 legitimately POSTs to
     * oauth2.googleapis.com to exchange an authorization code for an access token -- that call
     * mutates no Google *resource* (no user, licence or report is touched), so it must not trip
     * this guard.
     *
     * An earlier version of this test allowlisted "admin.googleapis.com" and
     * "licensing.googleapis.com" specifically, to let that OAuth POST through. That was wrong:
     * the Directory API is also served at
     * "https://www.googleapis.com/admin/directory/v1/users/{id}", which is neither allowlisted
     * host, so a mutating call written against that alias -- or any other Google host nobody
     * has thought to allowlist yet -- would have passed the guard silently. An allowlist denies
     * nothing it hasn't heard of. Subtracting the one known-legitimate host and then denying
     * "googleapis.com" generally keeps the OAuth exchange passing while still denying every
     * other Google host by default. Do not go back to an allowlist here.
     */
    @Test
    fun `no source performs a mutating HTTP call to a Google host`() {
        val offenders = mainSources.filter { file ->
            val text = file.readText()
            val textExcludingOAuthHost = text.replace("oauth2.googleapis.com", "")
            listOf(".delete(", ".put(", ".patch(", ".post(").any { it in text } &&
                "googleapis.com" in textExcludingOAuthHost
        }
        assertThat(offenders).describedAs("mutating Google call").isEmpty()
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

    /**
     * The decision engines (dormancy, pricing, savings, ai) and the money type are pure functions
     * of their inputs -- no I/O, no ambient clock, no Spring annotations. That purity is what
     * lets them be tested exhaustively with no database, no network and no Spring context.
     * `EngineConfig` wires them as beans for stages that need them injected, precisely so this
     * property never has to be traded away for DI convenience -- see that class's KDoc. This
     * guard exists because the trade is invisible in the moment it happens: annotating an
     * engine directly still compiles, still passes every existing test, and only shows up as a
     * slower, container-dependent suite once enough of the engines have followed the same
     * precedent.
     */
    @Test
    fun `the decision engines stay free of framework annotations`() {
        val engineSources = mainSources.filter {
            it.path.contains("/dormancy/") || it.path.contains("/pricing/") ||
                it.path.contains("/savings/") || it.path.contains("/money/") ||
                it.path.contains("/ai/") ||
                it.path.contains("/history/") ||
                it.path.contains("/renewal/") ||
                it.path.contains("/hygiene/")
        }
        assertThat(engineSources).describedAs("engine source scan").isNotEmpty()
        val offenders = engineSources.filter { "org.springframework" in it.readText() }
        assertThat(offenders).describedAs("Spring annotation in a pure engine").isEmpty()
    }

    /** Change digests (docs/superpowers/specs/2026-09-28-change-digest-email-design.md): SES is
     *  reached only through [com.licencereclaim.digest.MailSender], so nothing else can send email. */
    @Test
    fun `only the digest package may use the SES SDK`() {
        val offenders = mainSources.filter { f ->
            f.readText().contains("software.amazon.awssdk.services.sesv2") &&
                !f.path.replace('\\', '/').contains("/com/licencereclaim/digest/")
        }
        assertThat(offenders.map { it.path }).isEmpty()
        assertThat(mainSources.filter { it.readText().contains("software.amazon.awssdk.services.sesv2") }).isNotEmpty()
    }

    @Test
    fun `only the insight package may use the Anthropic SDK or reach Bedrock`() {
        val offenders = mainSources.filter { f ->
            val text = f.readText()
            (text.contains("com.anthropic") || text.contains("bedrock-mantle") || text.contains("amazonaws.com")) &&
                !f.path.replace('\\', '/').contains("/com/licencereclaim/insight/")
        }
        assertThat(offenders.map { it.path }).isEmpty()
    }
}
