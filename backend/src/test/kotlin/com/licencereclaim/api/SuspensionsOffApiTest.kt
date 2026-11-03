package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.ActionOutcome
import com.licencereclaim.agent.ActionsTestBase
import com.licencereclaim.agent.CreatedVia
import com.licencereclaim.agent.DecisionChannel
import com.licencereclaim.agent.ProposalCandidate
import com.licencereclaim.agent.ProposalDecisionService
import com.licencereclaim.agent.ProposalKind
import com.licencereclaim.agent.ProposalState
import com.licencereclaim.agent.Realisable
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.auth.OAuthScopes
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.ActionRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.ProposalRepository
import com.licencereclaim.signedIn
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.MediaType
import org.springframework.test.context.TestPropertySource
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import java.time.Duration
import java.time.Instant
import java.util.UUID

/**
 * Suspensions off, actions on: production until Google has verified `admin.directory.user`
 * (docs/OAUTH-VERIFICATION.md). Releases run; nothing proposes, approves, runs or asks Google's
 * permission for a suspension, even if the admin holds that permission from before.
 */
@TestPropertySource(properties = ["agent.suspensions-enabled=false"])
class SuspensionsOffApiTest : ActionsTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var proposalRepo: ProposalRepository
    @Autowired lateinit var actionRepo: ActionRepository
    @Autowired lateinit var decisions: ProposalDecisionService

    private val base = "/api/v1/agent"

    private fun scanned(tag: String): UUID {
        seedPrices()
        val tenant = tenants.create("C-suspensions-off-$tag", "suspensions-off-$tag.test")
        credentials.save(tenant.id, "Admin@agent.test", "refresh-$tag", listOf("scope", OAuthScopes.DIRECTORY_WRITE))
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id
    }

    private fun MockHttpServletRequestDsl.admin(tenantId: UUID) {
        signedIn(tenantId)
        sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "admin@agent.test")
    }

    private fun getJson(tenantId: UUID, path: String): JsonNode =
        objectMapper.readTree(mockMvc.get(path) { admin(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private fun allProposals(tenantId: UUID): List<JsonNode> {
        val out = mutableListOf<JsonNode>()
        var page = 0
        while (true) {
            val rows = getJson(tenantId, "$base/proposals?state=PROPOSED&size=50&page=$page").toList()
            if (rows.isEmpty()) return out
            out += rows
            page++
        }
    }

    private fun post(tenantId: UUID, path: String, body: String) = mockMvc.post(path) {
        admin(tenantId)
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    /** A suspension from before the switch went off: the only way such a row can exist. */
    private fun storedProposal(tenantId: UUID, seat: UUID, kind: ProposalKind = ProposalKind.SUSPEND_USER): UUID {
        val now = Instant.now()
        val candidate = ProposalCandidate(kind, SubjectType.SEAT, seat, null, emptyList(), null, null, null, Realisable.NONE, "No activity.")
        return proposalRepo.insertAll(tenantId, listOf(candidate), now, now.plus(Duration.ofDays(14)), CreatedVia.ADMIN).single()
    }

    @Test
    fun `a scan proposes releases and no suspension`() {
        val t = scanned("scan")
        val kinds = allProposals(t).map { it["kind"].asText() }
        assertThat(kinds).contains("RELEASE_LICENCE").doesNotContain("SUSPEND_USER")
    }

    @Test
    fun `the admin cannot propose a suspension`() {
        val t = scanned("propose")
        val seat = seatIdByEmailPrefix(t, "bs-dormant-1@")
        post(t, "$base/proposals", """{"seatId":"$seat","kind":"SUSPEND_USER"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("NOT_ELIGIBLE") }
        }
    }

    @Test
    fun `a stored suspension is refused at approval, alone and in approve-all, and nothing reaches Google`() {
        val t = scanned("approve")
        val id = storedProposal(t, seatIdByEmailPrefix(t, "bs-dormant-1@"))
        post(t, "$base/proposals/$id/decision", """{"decision":"APPROVE"}""").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("ACTIONS_UNAVAILABLE") }
        }
        val all = decisions.approveAll(tenants.find(t)!!, listOf(id), "admin@agent.test")!!
        assertThat(all.approved).isEmpty()
        assertThat(all.refused).containsExactly(id to "ACTIONS_UNAVAILABLE")
        assertThat(proposalRepo.find(t, id)!!.state).isEqualTo(ProposalState.PROPOSED)
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `a suspension approved before the switch went off is skipped, even with the scope held`() {
        val t = scanned("execute")
        val id = storedProposal(t, seatIdByEmailPrefix(t, "bs-dormant-1@"))
        assertThat(proposalRepo.decide(t, id, ProposalState.APPROVED, "admin@agent.test", DecisionChannel.APP, null, null, Instant.now())).isTrue()
        val record = executor.execute(tenants.find(t)!!, id)!!
        assertThat(record.outcome).isEqualTo(ActionOutcome.SKIPPED_CHANGED)
        assertThat(record.reason).isEqualTo("SUSPENSIONS_OFF")
        assertThat(writer.calls).isEmpty()
    }

    @Test
    fun `undoing a suspension is refused while the permission is out of use`() {
        val t = scanned("undo")
        val id = storedProposal(t, seatIdByEmailPrefix(t, "bs-dormant-1@"))
        val now = Instant.now()
        assertThat(proposalRepo.decide(t, id, ProposalState.APPROVED, "admin@agent.test", DecisionChannel.APP, null, null, now)).isTrue()
        val p = proposalRepo.find(t, id)!!
        val action = actionRepo.claim(t, p, null, p.decidedBy, p.decidedAt, now)!!
        actionRepo.finish(t, action, null, null, ActionOutcome.DONE, null, now)
        post(t, "$base/actions/$action/undo", "{}").andExpect {
            status { isConflict() }
            jsonPath("$.reason") { value("ACTIONS_UNAVAILABLE") }
        }
    }

    @Test
    fun `a release still runs`() {
        val t = scanned("release")
        val seat = seatIdByEmailPrefix(t, "bs-dormant-0@")
        val release = allProposals(t).first { it["seatId"].asText() == seat.toString() && it["kind"].asText() == "RELEASE_LICENCE" }
        post(t, "$base/proposals/${release["id"].asText()}/decision", """{"decision":"APPROVE"}""").andExpect { status { isOk() } }
        assertThat(writer.calls.map { it.endpoint }).contains("licensing.licenseAssignments.delete")
    }

    @Test
    fun `Google's permission screen for suspending is not offered`() {
        val t = scanned("grant")
        mockMvc.get("/oauth2/grant?return=%2Fsettings") { admin(t) }.andExpect { status { isNotFound() } }
    }

    @Test
    fun `the session and the settings tell the app suspensions are off`() {
        val t = scanned("dto")
        assertThat(getJson(t, "/api/v1/session")["suspensionsEnabled"].asBoolean()).isFalse()
        assertThat(getJson(t, "$base/settings")["suspensionsEnabled"].asBoolean()).isFalse()
    }
}
