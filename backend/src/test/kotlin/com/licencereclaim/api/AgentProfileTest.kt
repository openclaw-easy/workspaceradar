package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.agent.PreferenceKind
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.signedIn
import com.licencereclaim.auth.OAuthController
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import java.time.Instant
import java.util.UUID

/** "Your domain as I see it" (agent step 3a, spec §3), through the real request pipeline. */
class AgentProfileTest : AgentTestBase() {
    @Autowired lateinit var credentials: CredentialRepository
    @Autowired lateinit var findingRepo: FindingRepository
    @Autowired lateinit var seatRepo: SeatRepository
    @Autowired lateinit var prefRepo: AgentPreferenceRepository

    private val base = "/api/v1/agent"

    private fun scanned(tag: String): Pair<UUID, UUID> {
        seedPrices()
        val tenant = tenants.create("C-profile-$tag", "profile-$tag.test")
        credentials.save(tenant.id, "admin@profile-$tag.test", "refresh-$tag", listOf("scope"))
        val job = orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, FixtureDomain.client, FixtureDomain.TODAY)
        return tenant.id to job.id
    }

    private fun MockHttpServletRequestDsl.admin(tenantId: UUID) {
        signedIn(tenantId)
        sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, credentials.adminEmail(tenantId) ?: "admin@profile.test")
    }

    private fun profile(tenantId: UUID): JsonNode =
        objectMapper.readTree(mockMvc.get("$base/profile") { admin(tenantId) }.andExpect { status { isOk() } }.andReturn().response.contentAsString)

    private fun hygiene(kind: FindingKind, seat: UUID) =
        FindingCandidate(kind, SubjectType.SEAT, seat, null, null, null, null, Confidence.HIGH)

    @Test
    fun `the profile lists licences by SKU, judged seats, admins and the plan`() {
        val (tenantId, jobId) = scanned("full")
        val ids = seatRepo.emails(tenantId).keys.toList()
        val keep = findingRepo.open(tenantId).map { it.key }.toSet()
        findingRepo.reconcile(
            tenantId, jobId, Instant.now(),
            listOf(hygiene(FindingKind.SOLE_SUPER_ADMIN, ids[0]), hygiene(FindingKind.ADMIN_ROLE, ids[1]), hygiene(FindingKind.ADMIN_ROLE, ids[2])),
            keep,
        )
        val p = profile(tenantId)
        assertThat(p["answered"].asBoolean()).isFalse()
        assertThat(p["skus"].map { it["skuId"].asText() to it["count"].asInt() }).containsExactly(
            FixtureDomain.SKU_STANDARD to 204, FixtureDomain.SKU_PLUS to 80, FixtureDomain.SKU_ENTERPRISE to 30, FixtureDomain.SKU_FRONTLINE to 2,
        )
        assertThat(p["skus"].all { it["name"].asText().isNotBlank() }).isTrue()
        assertThat(p["seats"].asInt()).isEqualTo(FixtureDomain.EXPECTED_ACTIVE_SEATS + FixtureDomain.EXPECTED_DORMANT_SEATS)
        assertThat(p["notJudged"].asInt()).isEqualTo(FixtureDomain.EXPECTED_UNKNOWN_SEATS)
        assertThat(p["adminRoles"].asInt()).isEqualTo(2)
        assertThat(p["soleSuperAdmin"].asBoolean()).isTrue()
        assertThat(p["planType"].asText()).isEqualTo(tenants.find(tenantId)!!.planType.name)
        assertThat(p["renewalDate"].isNull).isTrue()
    }

    @Test
    fun `idle seats - biggest first, at most 10, none already ignored`() {
        val (tenantId, _) = scanned("idle")
        val before = profile(tenantId)["idleSeats"]
        assertThat(before.size()).isEqualTo(10)
        val top = before[0]["seatId"].asText()
        prefRepo.add(tenantId, PreferenceKind.IGNORE_SEAT, top, null, "admin@profile.test")
        val after = profile(tenantId)["idleSeats"]
        assertThat(after.size()).isEqualTo(10)
        assertThat(after.map { it["seatId"].asText() }).doesNotContain(top)
        val figures = after.map { it["monthlyMinor"].asLong() }
        assertThat(figures).isSortedAccordingTo(Comparator.reverseOrder())
        assertThat(after[0]["email"].asText()).endsWith("@fixture.example")
        assertThat(after[0]["currency"].asText()).isEqualTo("EUR")
        assertThat(after[0]["skuName"].asText()).isNotBlank()
    }

    @Test
    fun `answered is remembered and the first time is kept`() {
        val (tenantId, _) = scanned("ans")
        mockMvc.put("$base/profile/answered") { admin(tenantId) }.andExpect { status { isNoContent() } }
        val first = tenants.find(tenantId)!!.profileAnsweredAt
        assertThat(first).isNotNull()
        assertThat(profile(tenantId)["answered"].asBoolean()).isTrue()
        Thread.sleep(20)
        mockMvc.put("$base/profile/answered") { admin(tenantId) }.andExpect { status { isNoContent() } }
        assertThat(tenants.find(tenantId)!!.profileAnsweredAt).isEqualTo(first)
    }

    @Test
    fun `another tenant's session sees its own profile only`() {
        val (a, _) = scanned("iso-a")
        val b = tenants.create("C-profile-iso-b", "profile-iso-b.test").id
        assertThat(profile(a)["skus"].size()).isEqualTo(4)
        mockMvc.get("$base/profile") { admin(b) }.andExpect { status { isNoContent() } }
        mockMvc.put("$base/profile/answered") { admin(b) }.andExpect { status { isNoContent() } }
        assertThat(tenants.find(a)!!.profileAnsweredAt).isNull()
    }

    @Test
    fun `signed out is 401`() {
        mockMvc.get("$base/profile").andExpect { status { isUnauthorized() } }
        mockMvc.put("$base/profile/answered").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `no finished scan is 204`() {
        val t = tenants.create("C-profile-none", "profile-none.test").id
        mockMvc.get("$base/profile") { admin(t) }.andExpect { status { isNoContent() } }
    }
}
