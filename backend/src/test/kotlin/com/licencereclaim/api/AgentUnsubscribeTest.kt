package com.licencereclaim.api

import com.licencereclaim.agent.AGENT_TEST_KEY
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.AgentTokens
import com.licencereclaim.agent.RoutineKind
import com.licencereclaim.persistence.AgentRoutineRepository
import com.licencereclaim.persistence.CredentialRepository
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import java.util.UUID

/** The unsubscribe link in every agent email: asks on GET, switches off on POST, only for the recipient it was issued to. */
class AgentUnsubscribeTest : AgentTestBase() {
    @Autowired lateinit var routines: AgentRoutineRepository
    @Autowired lateinit var credentials: CredentialRepository

    private val tokens = AgentTokens(AGENT_TEST_KEY)

    private fun tenantWithRoutines(tag: String, recipient: String = "admin@unsub-$tag.test"): UUID {
        val tenant = tenants.create("C-unsub-$tag", "unsub-$tag.test")
        listOf(RoutineKind.WEEKLY_BRIEFING, RoutineKind.CHANGES).forEach {
            routines.set(tenant.id, it, true, recipient, recipient, Instant.now())
        }
        return tenant.id
    }

    private fun enabled(tenantId: UUID) = routines.list(tenantId).filter { it.enabled }.map { it.kind }

    @Test
    fun `GET asks first and changes nothing, POST switches every routine for that recipient off`() {
        val tenantId = tenantWithRoutines("page")
        val token = tokens.issue(tenantId, "admin@unsub-page.test")

        val page = mockMvc.get("/agent/unsubscribe") { param("t", token) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        // Not the token: it is random base64url, which can hold "--" by chance (failed CI once, 2026-11-03).
        assertThat(page.replace(Regex("t=[^\"&]+"), "t=")).contains("<form method=\"post\"").contains("Radar").doesNotContain("--")
        // Light or dark by the system setting, in the public pages' dark ground (PublicPageTest ties that to the app's theme).
        assertThat(page).contains("<meta name=\"color-scheme\" content=\"light dark\"/>")
            .contains("@media (prefers-color-scheme:dark){:root{color-scheme:dark}body{color:#f1f5f9;background:#0b1120}}")
        // A GET, such as a mail scanner following the link, changes nothing.
        assertThat(enabled(tenantId)).hasSize(2)
        val action = Regex("action=\"([^\"]+)\"").find(page)!!.groupValues[1]
        assertThat(URLDecoder.decode(action.substringAfter("t="), StandardCharsets.UTF_8)).isEqualTo(token)

        mockMvc.post("/agent/unsubscribe") { param("t", token) }
            .andExpect { status { isOk() } }
            .andExpect { content { string(org.hamcrest.Matchers.containsString("won't get emails")) } }
        assertThat(enabled(tenantId)).isEmpty()
        // A second click is still "done", not an error.
        mockMvc.post("/agent/unsubscribe") { param("t", token) }.andExpect { status { isOk() } }
    }

    /** The reason the page's "--" guard above must not read the token. */
    @Test
    fun `a signed token can contain a double dash, and the page is fine with one`() {
        val tenantId = tenantWithRoutines("dash")
        val recipients = (0..20_000).asSequence().map { "admin+$it@unsub-dash.test" }
        val recipient = recipients.first { tokens.issue(tenantId, it).contains("--") }
        routines.set(tenantId, RoutineKind.WEEKLY_BRIEFING, true, recipient, recipient, Instant.now())

        val page = mockMvc.get("/agent/unsubscribe") { param("t", tokens.issue(tenantId, recipient)) }
            .andExpect { status { isOk() } }.andReturn().response.contentAsString
        assertThat(page).contains("--")
        assertThat(page.replace(Regex("t=[^\"&]+"), "t=")).doesNotContain("--")
    }

    @Test
    fun `the one-click POST works without the page`() {
        val tenantId = tenantWithRoutines("oneclick")
        // RFC 8058: the mail client POSTs this body to the List-Unsubscribe URL, with no Origin.
        mockMvc.post("/agent/unsubscribe?t=" + java.net.URLEncoder.encode(tokens.issue(tenantId, "admin@unsub-oneclick.test"), StandardCharsets.UTF_8)) {
            contentType = MediaType.APPLICATION_FORM_URLENCODED
            content = "List-Unsubscribe=One-Click"
        }.andExpect { status { isOk() } }
        assertThat(enabled(tenantId)).isEmpty()
    }

    @Test
    fun `a token for another tenant or an earlier recipient answers 400 and changes nothing`() {
        val a = tenantWithRoutines("a")
        val b = tenantWithRoutines("b", recipient = "admin@unsub-a.test")

        // Signed for tenant A: rewriting the tenant part to B breaks the signature.
        val forA = tokens.issue(a, "admin@unsub-a.test")
        val enc = Base64.getUrlEncoder().withoutPadding()
        val tamperedToB = enc.encodeToString(b.toString().toByteArray()) + "." + forA.substringAfter('.')
        mockMvc.post("/agent/unsubscribe") { param("t", tamperedToB) }.andExpect { status { isBadRequest() } }
        assertThat(enabled(b)).hasSize(2)

        // An earlier recipient's link cannot switch off a newer recipient's emails.
        val oldLink = tokens.issue(a, "old@unsub-a.test")
        mockMvc.post("/agent/unsubscribe") { param("t", oldLink) }.andExpect { status { isBadRequest() } }
        assertThat(enabled(a)).hasSize(2)
    }

    @Test
    fun `the token is checked against the lower-cased recipient`() {
        val tenantId = tenantWithRoutines("case", recipient = "Admin@Unsub-Case.test")
        mockMvc.post("/agent/unsubscribe") { param("t", tokens.issue(tenantId, "admin@unsub-case.test")) }.andExpect { status { isOk() } }
        assertThat(enabled(tenantId)).isEmpty()
    }

    @Test
    fun `a sample's link is accepted when no routine exists, and stores the weekly as explicitly off`() {
        val tenant = tenants.create("C-unsub-sample", "unsub-sample.test")
        credentials.save(tenant.id, "Admin@unsub-sample.test", "refresh-sample", listOf("scope"))
        mockMvc.post("/agent/unsubscribe") { param("t", tokens.issue(tenant.id, "admin@unsub-sample.test")) }.andExpect { status { isOk() } }
        // An absent row is the default the first subscription switches on; this one is the admin's own off.
        val row = routines.list(tenant.id).single()
        assertThat(row.kind).isEqualTo(RoutineKind.WEEKLY_BRIEFING)
        assertThat(row.enabled).isFalse()
        assertThat(row.recipient).isEqualTo("admin@unsub-sample.test")
        // A second click is still done, and stores nothing more.
        mockMvc.post("/agent/unsubscribe") { param("t", tokens.issue(tenant.id, "admin@unsub-sample.test")) }.andExpect { status { isOk() } }
        assertThat(routines.list(tenant.id)).hasSize(1)
        mockMvc.post("/agent/unsubscribe") { param("t", tokens.issue(tenant.id, "someone@unsub-sample.test")) }.andExpect { status { isBadRequest() } }
        assertThat(routines.list(tenant.id).single().enabled).isFalse()
    }

    @Test
    fun `a malformed link says so and changes nothing`() {
        mockMvc.get("/agent/unsubscribe") { param("t", "garbage") }.andExpect { status { isBadRequest() } }
        mockMvc.get("/agent/unsubscribe").andExpect { status { isBadRequest() } }
        mockMvc.post("/agent/unsubscribe") { param("t", "garbage") }.andExpect { status { isBadRequest() } }
        mockMvc.post("/agent/unsubscribe").andExpect { status { isBadRequest() } }
        val unknownTenant = Base64.getUrlEncoder().withoutPadding().encodeToString(UUID.randomUUID().toString().toByteArray()) + ".sig"
        mockMvc.post("/agent/unsubscribe") { param("t", unknownTenant) }.andExpect { status { isBadRequest() } }
    }
}

/** With the agent off, the unsubscribe path does not exist. */
class AgentUnsubscribeOffTest : ApiTestBase() {
    @Test
    fun `the agent off serves nothing`() {
        mockMvc.get("/agent/unsubscribe") { param("t", "anything.sig") }.andExpect { status { isNotFound() } }
        mockMvc.post("/agent/unsubscribe") { param("t", "anything.sig") }.andExpect { status { isNotFound() } }
    }
}
