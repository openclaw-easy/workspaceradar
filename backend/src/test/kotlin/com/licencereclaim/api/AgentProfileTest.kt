package com.licencereclaim.api

import com.fasterxml.jackson.databind.JsonNode
import com.licencereclaim.agent.AgentTestBase
import com.licencereclaim.agent.FindingCandidate
import com.licencereclaim.agent.FindingKind
import com.licencereclaim.agent.PreferenceKind
import com.licencereclaim.agent.SubjectType
import com.licencereclaim.auth.OAuthController
import com.licencereclaim.dormancy.Confidence
import com.licencereclaim.google.ActivitySignalMapper
import com.licencereclaim.google.AddOnListing
import com.licencereclaim.google.AddOnProducts
import com.licencereclaim.google.AddOnRead
import com.licencereclaim.google.FakeGoogleWorkspaceClient
import com.licencereclaim.google.FixtureDomain
import com.licencereclaim.google.GoogleUser
import com.licencereclaim.google.LicenceAssignment
import com.licencereclaim.money.Currency
import com.licencereclaim.persistence.AgentPreferenceRepository
import com.licencereclaim.persistence.CredentialRepository
import com.licencereclaim.persistence.FindingRepository
import com.licencereclaim.persistence.SeatRepository
import com.licencereclaim.pricing.PriceProvenance
import com.licencereclaim.signedIn
import java.time.Instant
import java.util.UUID
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.MockHttpServletRequestDsl
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put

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
        assertThat(p["seats"].asInt()).isEqualTo(FixtureDomain.EXPECTED_TOTAL_SEATS)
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
        val first = Instant.parse("2026-01-01T00:00:00Z")
        jdbc.sql("update tenant set profile_answered_at = ? where id = ?").params(java.sql.Timestamp.from(first), tenantId).update()
        assertThat(profile(tenantId)["answered"].asBoolean()).isTrue()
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

    @Test
    fun `a signed-in admin who is not the credential holder is refused and nothing is stored`() {
        val (tenantId, _) = scanned("guard")
        mockMvc.put("$base/profile/answered") {
            signedIn(tenantId)
            sessionAttr(OAuthController.ADMIN_EMAIL_ATTRIBUTE, "someone-else@profile.test")
        }.andExpect { status { isConflict() } }
        assertThat(tenants.find(tenantId)!!.profileAnsweredAt).isNull()
    }

    /** Leaves only the idle findings of [seats] open, so the profile's list shows exactly those. */
    private fun onlyIdle(tenantId: UUID, seats: Collection<UUID>) {
        jdbc.sql("update agent_finding set admin_state = 'IGNORED' where tenant_id = ? and kind in ('DORMANT_SEAT', 'SUSPENDED_STILL_LICENSED') and not (subject_id = any(?))")
            .params(tenantId, seats.toTypedArray()).update()
    }

    @Test
    fun `an idle finding with no SKU has a null skuName, and a non-EUR figure keeps its currency, after every EUR one`() {
        val (tenantId, jobId) = scanned("odd")
        val eur = findingRepo.open(tenantId).first { it.kind == FindingKind.DORMANT_SEAT && it.monthlyMinor != null && it.currency == Currency.EUR }
        val seat = seatRepo.emails(tenantId).keys.first { it != eur.subjectId }
        val unpricedSeat = seatRepo.emails(tenantId).keys.first { it != eur.subjectId && it != seat }
        val keep = findingRepo.open(tenantId).map { it.key }.toSet()
        findingRepo.reconcile(
            tenantId, jobId, Instant.now(),
            listOf(
                FindingCandidate(FindingKind.SUSPENDED_STILL_LICENSED, SubjectType.SEAT, seat, null, 9_999_999L, Currency.USD, PriceProvenance.ADMIN_DECLARED, Confidence.HIGH),
                FindingCandidate(FindingKind.SUSPENDED_STILL_LICENSED, SubjectType.SEAT, unpricedSeat, "x", null, null, null, Confidence.HIGH),
            ),
            keep - findingRepo.open(tenantId).filter { it.subjectId == seat || it.subjectId == unpricedSeat }.map { it.key }.toSet(),
        )
        onlyIdle(tenantId, listOf(eur.subjectId!!, seat, unpricedSeat))
        val rows = profile(tenantId)["idleSeats"]
        // The tenant's currency first, whatever the size of a figure in another; unpriced last.
        assertThat(rows.map { it["seatId"].asText() }).containsExactly(eur.subjectId.toString(), seat.toString(), unpricedSeat.toString())
        val row = rows[1]
        assertThat(row["skuName"].isNull).isTrue()
        assertThat(row["currency"].asText()).isEqualTo("USD")
        assertThat(row["monthlyMinor"].asLong()).isEqualTo(9_999_999L)
    }

    @Test
    fun `a dormant seat that holds no licence is not in the idle list`() {
        val (tenantId, _) = scanned("nolicence")
        val idle = findingRepo.open(tenantId).filter { it.kind == FindingKind.DORMANT_SEAT && it.monthlyMinor != null }
        val (bare, kept) = idle[0] to idle[1]
        // The biggest figure, and no licence listed: it would head the list if a licence-less seat counted.
        jdbc.sql("update agent_finding set details = jsonb_set(details, '{skuIds}', '[]'::jsonb), monthly_minor = 99999999 where id = ?").param(bare.id).update()
        onlyIdle(tenantId, listOf(bare.subjectId!!, kept.subjectId!!))
        assertThat(profile(tenantId)["idleSeats"].map { it["seatId"].asText() }).containsExactly(kept.subjectId.toString())
    }

    @Test
    fun `the profile counts archived accounts by their Archived User SKU, and Vault Former Employee seats`() {
        seedPrices()
        val tenant = tenants.create("C-profile-archived", "profile-archived.test")
        credentials.save(tenant.id, "admin@profile-archived.test", "refresh-archived", listOf("scope"))
        val users = FixtureDomain.client.listUsers()
        fun archivedUser(id: String) = GoogleUser(id, "$id@profile-archived.test", false, true, "/", Instant.parse("2020-01-01T00:00:00Z"), null)
        val gone = listOf(archivedUser("arch-1"), archivedUser("arch-2"))
        val full = ActivitySignalMapper().parameterNames()
        val client = FakeGoogleWorkspaceClient(
            users + gone, FixtureDomain.client.listLicenceAssignments(),
            usageByDate = FixtureDomain.sampleDates.associateWith { FixtureDomain.client.getUserUsageReport(it, full).rows },
            addOns = AddOnListing(
                gone.map { LicenceAssignment(it.primaryEmail, "101034", "1010340002", "Business Standard - Archived User") } +
                    LicenceAssignment(users[3].primaryEmail, "Google-Vault", "Google-Vault-Former-Employee", "Google Vault - Former Employee"),
                AddOnProducts.IDS.associateWith { AddOnRead.READ },
            ),
        )
        orchestrator.runNow(tenant.id, FixtureDomain.THRESHOLD_DAYS, client, FixtureDomain.TODAY)

        val body = profile(tenant.id)
        assertThat(body["archived"].map { it["name"].asText() to it["count"].asInt() }).containsExactly("Business Standard - Archived User" to 2)
        assertThat(body["vaultFormerEmployees"].asInt()).isEqualTo(1)
    }
}
